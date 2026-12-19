const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const ADMIN_UID = "habib_admin_uid";
const ADMIN_EMAIL = "habib1583203@gmail.com";

before(async () => {
  const storageRules = fs.readFileSync("./storage.rules", "utf8");
  const firestoreRules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules: firestoreRules,
      host: "127.0.0.1",
      port: 8085,
    },
    storage: {
      rules: storageRules,
      host: "127.0.0.1",
      port: 9199,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

test("Storage: Unauthenticated & ordinary user access control, unauthorized paths, MIME/size limits, cross-user isolation, and visibility relocation cleanup", async () => {
  const adminStorage = testEnv
    .authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true })
    .storage();
  const unverifiedAdminStorage = testEnv
    .authenticatedContext("spoof_uid", { email: ADMIN_EMAIL, email_verified: false })
    .storage();
  const aliceStorage = testEnv
    .authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true })
    .storage();
  const bobStorage = testEnv
    .authenticatedContext(BOB_UID, { email: "bob@example.com", email_verified: true })
    .storage();
  const unauthStorage = testEnv.unauthenticatedContext().storage();

  const samplePng = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);

  // 1. Admin uploads valid PUBLIC, PRIVATE, ADMIN_ONLY media
  await assertSucceeds(
    adminStorage.ref("creator_media/public/portrait.png").put(samplePng, {
      contentType: "image/png",
    })
  );
  await assertSucceeds(
    adminStorage.ref("creator_media/private/family.png").put(samplePng, {
      contentType: "image/png",
    })
  );
  await assertSucceeds(
    adminStorage.ref("creator_media/admin_only/internal.png").put(samplePng, {
      contentType: "image/png",
    })
  );

  // 2. Ordinary signed-in user can read PUBLIC media only
  await assertSucceeds(aliceStorage.ref("creator_media/public/portrait.png").getDownloadURL());

  // 3. Unauthenticated user denied ALL reads including PUBLIC, PRIVATE, ADMIN_ONLY
  await assertFails(unauthStorage.ref("creator_media/public/portrait.png").getDownloadURL());
  await assertFails(unauthStorage.ref("creator_media/private/family.png").getDownloadURL());
  await assertFails(unauthStorage.ref("creator_media/admin_only/internal.png").getDownloadURL());

  // 4. Ordinary & unverified users CANNOT read PRIVATE/ADMIN_ONLY or upload/delete anywhere under creator_media
  await assertFails(aliceStorage.ref("creator_media/private/family.png").getDownloadURL());
  await assertFails(aliceStorage.ref("creator_media/admin_only/internal.png").getDownloadURL());
  await assertFails(unverifiedAdminStorage.ref("creator_media/private/family.png").getDownloadURL());
  await assertFails(
    aliceStorage.ref("creator_media/public/hijack.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    aliceStorage.ref("creator_media/private/hijack.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    aliceStorage.ref("creator_media/admin_only/hijack.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    unverifiedAdminStorage.ref("creator_media/public/spoof.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    unverifiedAdminStorage.ref("creator_media/private/spoof.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    unverifiedAdminStorage.ref("creator_media/admin_only/spoof.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    aliceStorage.ref("creator_media/other/unauthorized.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    aliceStorage.ref("creator_media/public/nested/sub.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(aliceStorage.ref("creator_media/public/portrait.png").delete());

  // 5. Reject unsafe MIME types, empty uploads, invalid filenames, and >15MB payloads even from admin
  await assertFails(
    adminStorage.ref("creator_media/public/xss.svg").put(Buffer.from("<svg/>"), {
      contentType: "image/svg+xml",
    })
  );
  await assertFails(
    adminStorage.ref("creator_media/public/empty.png").put(Buffer.alloc(0), {
      contentType: "image/png",
    })
  );
  await assertFails(
    adminStorage.ref("creator_media/public/bad..name.png").put(samplePng, {
      contentType: "image/png",
    })
  );
  const oversized = Buffer.alloc(15 * 1024 * 1024 + 1024, 1);
  await assertFails(
    adminStorage.ref("creator_media/public/too_big.png").put(oversized, {
      contentType: "image/png",
    })
  );

  // 6. Per-user upload isolation
  await assertSucceeds(
    aliceStorage.ref(`users/${ALICE_UID}/uploads/note.png`).put(samplePng, { contentType: "image/png" })
  );
  await assertFails(bobStorage.ref(`users/${ALICE_UID}/uploads/note.png`).getDownloadURL());
  await assertFails(
    bobStorage.ref(`users/${ALICE_UID}/uploads/tamper.png`).put(samplePng, { contentType: "image/png" })
  );
  await assertFails(bobStorage.ref(`users/${ALICE_UID}/uploads/note.png`).delete());

  // 7. Visibility change cleanup: admin moves portrait from public to private and deletes public object
  await assertSucceeds(
    adminStorage.ref("creator_media/private/portrait.png").put(samplePng, { contentType: "image/png" })
  );
  await assertSucceeds(adminStorage.ref("creator_media/public/portrait.png").delete());
  await assert.rejects(
    () => aliceStorage.ref("creator_media/public/portrait.png").getDownloadURL(),
    (err) => err && err.code === "storage/object-not-found"
  );
  await assertFails(aliceStorage.ref("creator_media/private/portrait.png").getDownloadURL());

  // 8. Bind immutable single-owner UID lock in the named Firestore DB and verify secondary UIDs cannot access or mutate Storage
  const dbId = "ai-studio-android-alphaai-9a97a866-c9e8-4d5d-bc92-a0b5b0b065d0";
  const createOwnerResp = await fetch(
    `http://127.0.0.1:8085/v1/projects/${PROJECT_ID}/databases/${dbId}/documents/admin_owner?documentId=primary`,
    {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer owner",
      },
      body: JSON.stringify({
        fields: {
          ownerUid: { stringValue: ADMIN_UID },
          ownerEmail: { stringValue: ADMIN_EMAIL },
          isOwnerLocked: { booleanValue: true },
          boundAt: { timestampValue: new Date(Date.now() - 1000).toISOString() },
        },
      }),
    }
  );
  assert.ok(createOwnerResp.ok, `Expected Firestore owner seed ok, got ${createOwnerResp.status}`);

  // Once primary owner UID is bound in Firestore, secondary UID with the same verified email is denied all admin Storage operations
  const secondaryHijackStorage = testEnv
    .authenticatedContext("second_uid_hijack", { email: ADMIN_EMAIL, email_verified: true })
    .storage();

  await assertFails(secondaryHijackStorage.ref("creator_media/private/family.png").getDownloadURL());
  await assertFails(secondaryHijackStorage.ref("creator_media/admin_only/internal.png").getDownloadURL());
  await assertFails(
    secondaryHijackStorage.ref("creator_media/public/spoof.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    secondaryHijackStorage.ref("creator_media/private/spoof.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(
    secondaryHijackStorage.ref("creator_media/admin_only/spoof.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(secondaryHijackStorage.ref("creator_media/private/family.png").delete());
  await assertFails(secondaryHijackStorage.ref("creator_media/admin_only/internal.png").delete());

  // Bound single owner retains full Storage access (public, private, admin_only)
  await assertSucceeds(adminStorage.ref("creator_media/private/family.png").getDownloadURL());
  await assertSucceeds(adminStorage.ref("creator_media/admin_only/internal.png").getDownloadURL());
  await assertSucceeds(
    adminStorage.ref("creator_media/admin_only/bound_ok.png").put(samplePng, { contentType: "image/png" })
  );
  await assertSucceeds(
    adminStorage.ref("creator_media/public/bound_public.png").put(samplePng, { contentType: "image/png" })
  );
  await assertFails(secondaryHijackStorage.ref("creator_media/public/bound_public.png").delete());
  await assertSucceeds(aliceStorage.ref("creator_media/public/bound_public.png").getDownloadURL());
  await assertFails(aliceStorage.ref("creator_media/admin_only/bound_ok.png").getDownloadURL());
});
