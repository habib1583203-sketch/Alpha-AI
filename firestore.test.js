const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const ADMIN_UID = "habib_admin_uid";
const ADMIN_EMAIL = "habib1583203@gmail.com";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validAdminDocPayload(uid, now) {
  return {
    adminUid: uid,
    adminEmail: ADMIN_EMAIL,
    isAdmin: true,
    passwordHash: "a".repeat(64),
    passwordSalt: "b".repeat(32),
    hashAlgorithm: "PBKDF2WithHmacSHA256",
    mustChangeInitialPin: false,
    sessionTimeoutMinutes: 15,
    createdAt: now,
    updatedAt: now,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: denied all reads and writes including creator_knowledge and admins", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("admins").doc(ADMIN_UID).get());
  await assertFails(
    unauthDb
      .collection("creator_knowledge")
      .where("visibility", "==", "PUBLIC")
      .get()
  );
  await assertFails(
    unauthDb
      .collection("creator_media")
      .where("visibility", "==", "PUBLIC")
      .get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .get()
  );
});

test("Authenticated owner: user profile create & partial update succeed; ghost field & cross-user fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      preferredName: "Ali",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredName: "Alice J",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 400),
    })
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").get());
});

test("Authenticated owner: Smart Memory CRUD, soft-delete, and restore match Kotlin sync payloads", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  const memRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("memory")
    .doc("mem_1");

  await assertSucceeds(
    memRef.set({
      userId: ALICE_UID,
      key: "ongoing_project",
      category: "project",
      content: "Alpha AI Android Assistant",
      isDeleted: false,
      clientUpdatedAtMs: Date.now(),
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("memory").get()
  );

  await assertSucceeds(
    memRef.update({
      isDeleted: true,
      deletedAt: new Date(Date.now() - 1000),
      clientUpdatedAtMs: Date.now(),
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("memory").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_1")
      .delete()
  );
});

test("Global safety net blocks arbitrary root collections", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("public_notes").doc("doc_1").get());
  await assertFails(
    aliceDb.collection("public_notes").doc("doc_1").set({ text: "nope" })
  );
});

test("Conversations and Messages CRUD, immutability, and cross-user isolation (even against Admin)", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true })
    .firestore();
  const now = new Date(Date.now() - 3000);

  const convRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("conversations")
    .doc("conv_1");

  await assertSucceeds(
    convRef.set({
      userId: ALICE_UID,
      title: "Alpha AI Discussion",
      isDeleted: false,
      createdAt: now,
      updatedAt: now,
    })
  );

  const msgRef = convRef.collection("messages").doc("msg_1");
  await assertSucceeds(
    msgRef.set({
      userId: ALICE_UID,
      conversationId: "conv_1",
      role: "user",
      content: "Hello Alpha AI",
      hasCreatorPhoto: false,
      createdAt: now,
    })
  );

  await assertFails(msgRef.update({ content: "Tampered" }));
  await assertFails(bobDb.doc(convRef.path).get());
  await assertFails(adminDb.doc(convRef.path).get());
  await assertFails(adminDb.doc(msgRef.path).get());
});

test("Admin Authorization & Single-Owner UID Lock: only verified owner can bind /admin_owner/primary; secondary UIDs, spoofed claims & tampering denied", async () => {
  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true })
    .firestore();
  const secondUidWithSameEmailDb = testEnv
    .authenticatedContext("second_uid_hijack", { email: ADMIN_EMAIL, email_verified: true })
    .firestore();
  const unverifiedAdminDb = testEnv
    .authenticatedContext("spoof_uid", { email: ADMIN_EMAIL, email_verified: false })
    .firestore();
  const aliceDb = testEnv
    .authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true })
    .firestore();

  const now = new Date(Date.now() - 2000);

  // 1. Ordinary & unverified users CANNOT create /admin_owner/primary (even spoofing ownerEmail/ownerUid)
  await assertFails(
    aliceDb.collection("admin_owner").doc("primary").set({
      ownerUid: ALICE_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("admin_owner").doc("primary").set({
      ownerUid: ADMIN_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertFails(
    unverifiedAdminDb.collection("admin_owner").doc("primary").set({
      ownerUid: "spoof_uid",
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );

  // 1b. Even the verified bootstrap owner CANNOT write malformed or unlocked binding docs
  await assertFails(
    adminDb.collection("admin_owner").doc("primary").set({
      ownerUid: ADMIN_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: false,
      boundAt: now,
    })
  );
  await assertFails(
    adminDb.collection("admin_owner").doc("primary").set({
      ownerUid: ALICE_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertFails(
    adminDb.collection("admin_owner").doc("primary").set({
      ownerUid: ADMIN_UID,
      ownerEmail: "wrong@example.com",
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertFails(
    adminDb.collection("admin_owner").doc("primary").set({
      ownerUid: ADMIN_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
      extraField: "disallowed",
    })
  );

  // 2. Authorized owner binds immutable /admin_owner/primary & /admins/{uid}
  await assertSucceeds(
    adminDb.collection("admin_owner").doc("primary").set({
      ownerUid: ADMIN_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertSucceeds(adminDb.collection("admin_owner").doc("primary").get());
  await assertSucceeds(
    adminDb.collection("admins").doc(ADMIN_UID).set(validAdminDocPayload(ADMIN_UID, now))
  );
  await assertSucceeds(adminDb.collection("admins").doc(ADMIN_UID).get());
  await assertSucceeds(
    adminDb
      .collection("admins")
      .doc(ADMIN_UID)
      .collection("activity")
      .doc("act_1")
      .set({
        adminUid: ADMIN_UID,
        action: "INITIAL_SETUP_COMPLETED",
        details: "Owner UID locked + strong PBKDF2 password configured",
        createdAt: now,
      })
  );

  // Seed private ADMIN_ONLY knowledge & media plus an ordinary user profile to verify strict isolation
  await assertSucceeds(
    adminDb.collection("creator_knowledge").doc("k_owner_secret").set({
      title: "Admin Only Vault",
      content: "Strictly private admin-only document.",
      category: "Notes & Documents",
      visibility: "ADMIN_ONLY",
      tags: ["vault"],
      linkedMediaIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    adminDb.collection("creator_media").doc("m_owner_secret").set({
      title: "Admin Only Media",
      caption: "Private internal asset",
      category: "Gallery",
      visibility: "ADMIN_ONLY",
      storagePath: "creator_media/admin_only/internal.png",
      downloadUrl: "https://example.com/internal.png",
      mimeType: "image/png",
      linkedKnowledgeIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      preferredName: "Ali",
      createdAt: now,
      updatedAt: now,
    })
  );

  // 3. /admin_owner/primary is strictly immutable (create/update/delete fail even for owner; secondary slot blocked)
  await assertFails(
    adminDb.collection("admin_owner").doc("primary").set({
      ownerUid: "replacement_uid",
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertFails(
    adminDb.collection("admin_owner").doc("primary").update({ ownerUid: "someone_else" })
  );
  await assertFails(adminDb.collection("admin_owner").doc("primary").delete());
  await assertFails(
    adminDb.collection("admin_owner").doc("secondary").set({
      ownerUid: ADMIN_UID,
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );

  // 4. Even a SECOND UID presenting the same verified email is strictly DENIED once primary owner is locked!
  await assertFails(secondUidWithSameEmailDb.collection("admin_owner").doc("primary").get());
  await assertFails(
    secondUidWithSameEmailDb.collection("admin_owner").doc("primary").set({
      ownerUid: "second_uid_hijack",
      ownerEmail: ADMIN_EMAIL,
      isOwnerLocked: true,
      boundAt: now,
    })
  );
  await assertFails(secondUidWithSameEmailDb.collection("admin_owner").doc("primary").delete());
  await assertFails(secondUidWithSameEmailDb.collection("admins").doc(ADMIN_UID).get());
  await assertFails(
    secondUidWithSameEmailDb.collection("admins").doc(ADMIN_UID).collection("activity").get()
  );
  await assertFails(
    secondUidWithSameEmailDb
      .collection("admins")
      .doc(ADMIN_UID)
      .collection("activity")
      .doc("act_hijack")
      .set({
        adminUid: ADMIN_UID,
        action: "HIJACK",
        details: "Should fail",
        createdAt: now,
      })
  );
  await assertFails(
    secondUidWithSameEmailDb
      .collection("admins")
      .doc("second_uid_hijack")
      .set(validAdminDocPayload("second_uid_hijack", now))
  );
  await assertFails(secondUidWithSameEmailDb.collection("creator_knowledge").doc("k_owner_secret").get());
  await assertFails(secondUidWithSameEmailDb.collection("creator_knowledge").get());
  await assertFails(
    secondUidWithSameEmailDb.collection("creator_knowledge").doc("hijack_rec").set({
      title: "Hijack",
      content: "Should fail",
      category: "Biography",
      visibility: "PUBLIC",
      tags: [],
      linkedMediaIds: [],
      authorUid: "second_uid_hijack",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(secondUidWithSameEmailDb.collection("creator_media").doc("m_owner_secret").get());
  await assertFails(
    secondUidWithSameEmailDb.collection("creator_media").doc("m_hijack").set({
      title: "Hijack Media",
      caption: "Should fail",
      category: "Gallery",
      visibility: "PUBLIC",
      storagePath: "creator_media/public/hijack.png",
      downloadUrl: "https://example.com/hijack.png",
      mimeType: "image/png",
      linkedKnowledgeIds: [],
      authorUid: "second_uid_hijack",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(secondUidWithSameEmailDb.collection("creator_media").doc("m_owner_secret").delete());
  await assertFails(secondUidWithSameEmailDb.collection("users").doc(ALICE_UID).get());

  // 5. Verified bound owner CAN perform legitimate password recovery/rotation while keeping immutable fields locked
  await assertSucceeds(
    adminDb.collection("admins").doc(ADMIN_UID).update({
      passwordHash: "c".repeat(64),
      passwordSalt: "d".repeat(32),
      mustChangeInitialPin: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // 6. Unverified spoofed admin & ordinary users CANNOT create, read, or list /admins, /activity, /admin_owner, or ADMIN_ONLY data
  await assertFails(
    unverifiedAdminDb
      .collection("admins")
      .doc("spoof_uid")
      .set(validAdminDocPayload("spoof_uid", now))
  );
  await assertFails(
    aliceDb
      .collection("admins")
      .doc(ALICE_UID)
      .set(validAdminDocPayload(ALICE_UID, now))
  );
  await assertFails(
    aliceDb
      .collection("admins")
      .doc(ADMIN_UID)
      .collection("activity")
      .doc("act_alice")
      .set({
        adminUid: ADMIN_UID,
        action: "UNAUTHORIZED_WRITE",
        details: "Must fail",
        createdAt: now,
      })
  );
  await assertFails(aliceDb.collection("admin_owner").doc("primary").get());
  await assertFails(aliceDb.collection("admin_owner").get());
  await assertFails(aliceDb.collection("admins").doc(ADMIN_UID).get());
  await assertFails(aliceDb.collection("admins").get());
  await assertFails(
    aliceDb.collection("admins").doc(ADMIN_UID).collection("activity").get()
  );
  await assertFails(aliceDb.collection("creator_knowledge").doc("k_owner_secret").get());
  await assertFails(aliceDb.collection("creator_media").doc("m_owner_secret").get());
  await assertFails(
    aliceDb.collection("creator_media").doc("m_alice_write").set({
      title: "Unauthorized Media",
      caption: "Must fail",
      category: "Gallery",
      visibility: "PUBLIC",
      storagePath: "creator_media/public/alice.png",
      downloadUrl: "https://example.com/alice.png",
      mimeType: "image/png",
      linkedKnowledgeIds: [],
      authorUid: ALICE_UID,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Creator Knowledge & Media Visibility: PUBLIC readable by signed-in users via filter; PRIVATE & ADMIN_ONLY blocked for ordinary users", async () => {
  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true })
    .firestore();
  const aliceDb = testEnv
    .authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true })
    .firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    adminDb.collection("admins").doc(ADMIN_UID).set(validAdminDocPayload(ADMIN_UID, now))
  );

  // Admin creates PUBLIC, PRIVATE, and ADMIN_ONLY knowledge records
  await assertSucceeds(
    adminDb.collection("creator_knowledge").doc("k_public").set({
      title: "Habibullah Bio",
      content: "Grade 10 CS developer from Pakistan who created Alpha AI.",
      category: "Biography",
      visibility: "PUBLIC",
      tags: ["habibullah", "creator"],
      eventDate: "2026",
      linkedMediaIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    adminDb.collection("creator_knowledge").doc("k_private").set({
      title: "Personal Draft Journal",
      content: "Private family reflection notes.",
      category: "Personal History",
      visibility: "PRIVATE",
      tags: ["draft"],
      linkedMediaIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    adminDb.collection("creator_knowledge").doc("k_admin_only").set({
      title: "Internal Admin Strategy",
      content: "Confidential roadmap notes.",
      category: "Notes & Documents",
      visibility: "ADMIN_ONLY",
      tags: ["internal"],
      linkedMediaIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Admin creates PUBLIC and PRIVATE media records
  await assertSucceeds(
    adminDb.collection("creator_media").doc("m_public").set({
      title: "Habibullah Portrait",
      caption: "Official public portrait",
      category: "Profile",
      visibility: "PUBLIC",
      storagePath: "creator_media/public/m_public.jpg",
      downloadUrl: "https://example.com/public.jpg",
      mimeType: "image/jpeg",
      linkedKnowledgeIds: ["k_public"],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    adminDb.collection("creator_media").doc("m_private").set({
      title: "Private Photo",
      caption: "Do not expose",
      category: "Gallery",
      visibility: "PRIVATE",
      storagePath: "creator_media/private/m_private.jpg",
      downloadUrl: "https://example.com/private.jpg",
      mimeType: "image/jpeg",
      linkedKnowledgeIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Ordinary signed-in user (Alice) CAN read PUBLIC documents and list with visibility == 'PUBLIC'
  const pubSnap = await assertSucceeds(
    aliceDb
      .collection("creator_knowledge")
      .where("visibility", "==", "PUBLIC")
      .get()
  );
  assert.equal(pubSnap.size, 1);
  await assertSucceeds(aliceDb.collection("creator_knowledge").doc("k_public").get());
  await assertSucceeds(
    aliceDb.collection("creator_media").where("visibility", "==", "PUBLIC").get()
  );

  // Ordinary user CANNOT read PRIVATE / ADMIN_ONLY docs or run unfiltered list queries
  await assertFails(aliceDb.collection("creator_knowledge").doc("k_private").get());
  await assertFails(aliceDb.collection("creator_knowledge").doc("k_admin_only").get());
  await assertFails(aliceDb.collection("creator_knowledge").get());
  await assertFails(aliceDb.collection("creator_media").doc("m_private").get());
  await assertFails(aliceDb.collection("creator_media").get());

  // Ordinary user CANNOT create, update, or delete creator knowledge or media
  await assertFails(
    aliceDb.collection("creator_knowledge").doc("k_public").update({
      content: "Tampered",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(aliceDb.collection("creator_knowledge").doc("k_public").delete());
  await assertFails(aliceDb.collection("creator_media").doc("m_public").delete());

  // Admin CAN list all records (PUBLIC + PRIVATE + ADMIN_ONLY) and update/delete
  const allAdminKnowledge = await assertSucceeds(adminDb.collection("creator_knowledge").get());
  assert.equal(allAdminKnowledge.size, 3);
  await assertSucceeds(adminDb.collection("creator_knowledge").doc("k_private").delete());
});

test("Privilege escalation & visibility transition: ordinary users blocked from /admins escalation; PUBLIC -> PRIVATE immediately hides records & media", async () => {
  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true })
    .firestore();
  const aliceDb = testEnv
    .authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true })
    .firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    adminDb.collection("admins").doc(ADMIN_UID).set(validAdminDocPayload(ADMIN_UID, now))
  );

  // Admin cannot flip immutable isAdmin=true or hijack adminUid during update; ordinary user cannot create/update /admins
  await assertFails(
    adminDb.collection("admins").doc(ADMIN_UID).update({
      isAdmin: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    aliceDb.collection("admins").doc(ALICE_UID).set(validAdminDocPayload(ALICE_UID, now))
  );
  await assertFails(
    aliceDb.collection("admins").doc(ADMIN_UID).update({
      mustChangeInitialPin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Admin creates PUBLIC knowledge + PUBLIC media, verified readable by Alice
  await assertSucceeds(
    adminDb.collection("creator_knowledge").doc("k_toggle").set({
      title: "Temporary Public Milestone",
      content: "Public achievement note",
      category: "Achievements",
      visibility: "PUBLIC",
      tags: ["milestone"],
      linkedMediaIds: [],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    adminDb.collection("creator_media").doc("m_toggle").set({
      title: "Temporary Public Photo",
      caption: "Will be moved private",
      category: "Workspace",
      visibility: "PUBLIC",
      storagePath: "creator_media/public/m_toggle.jpg",
      downloadUrl: "https://example.com/public/m_toggle.jpg",
      mimeType: "image/jpeg",
      linkedKnowledgeIds: ["k_toggle"],
      authorUid: ADMIN_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(aliceDb.collection("creator_knowledge").doc("k_toggle").get());
  await assertSucceeds(aliceDb.collection("creator_media").doc("m_toggle").get());

  // Ordinary user cannot mutate visibility or create spoofed records
  await assertFails(
    aliceDb.collection("creator_knowledge").doc("k_spoof").set({
      title: "Spoof",
      content: "Spoofed content",
      category: "Biography",
      visibility: "PUBLIC",
      tags: [],
      linkedMediaIds: [],
      authorUid: ALICE_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Admin switches both to PRIVATE & moves media path -> Alice immediately denied direct reads & excluded from PUBLIC queries
  const later = new Date(Date.now() - 300);
  await assertSucceeds(
    adminDb.collection("creator_knowledge").doc("k_toggle").update({
      visibility: "PRIVATE",
      updatedAt: later,
    })
  );
  await assertSucceeds(
    adminDb.collection("creator_media").doc("m_toggle").update({
      visibility: "PRIVATE",
      storagePath: "creator_media/private/m_toggle.jpg",
      downloadUrl: "https://example.com/private/m_toggle.jpg",
      updatedAt: later,
    })
  );

  await assertFails(aliceDb.collection("creator_knowledge").doc("k_toggle").get());
  await assertFails(aliceDb.collection("creator_media").doc("m_toggle").get());

  const pubKnowledgeAfter = await assertSucceeds(
    aliceDb.collection("creator_knowledge").where("visibility", "==", "PUBLIC").get()
  );
  assert.equal(pubKnowledgeAfter.size, 0);

  const pubMediaAfter = await assertSucceeds(
    aliceDb.collection("creator_media").where("visibility", "==", "PUBLIC").get()
  );
  assert.equal(pubMediaAfter.size, 0);
});

test("CloudBackupService payloads: chunked notes, soft-delete/restore, 4000-char rejection, conversation/message restore, and cross-user isolation", async () => {
  const path = require("node:path");
  const rulesPkgDir = path.dirname(require.resolve("@firebase/rules-unit-testing/package.json"));
  const { deleteField } = require(path.join(rulesPkgDir, "node_modules/firebase/firestore"));

  const aliceDb = testEnv
    .authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true })
    .firestore();
  const bobDb = testEnv
    .authenticatedContext(BOB_UID, { email: "bob@example.com", email_verified: true })
    .firestore();
  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true })
    .firestore();

  const created = new Date(Date.now() - 5000);
  const updated = new Date(Date.now() - 2000);
  const memCol = aliceDb.collection("users").doc(ALICE_UID).collection("memory");

  // 1. Multi-chunk note backup matching encodeNoteToMemoryChunks format (<= 4000 chars each)
  const chunk0Json = JSON.stringify({
    fmt: "alpha_note_v1",
    id: "note1",
    part: 0,
    parts: 2,
    subject: "CS",
    title: "Algorithms",
    noteType: "SUMMARY",
    language: "English",
    createdAt: Date.now() - 5000,
    updatedAt: Date.now() - 2000,
    content: "A".repeat(3200),
  });
  const chunk1Json = JSON.stringify({
    fmt: "alpha_note_v1",
    id: "note1",
    part: 1,
    parts: 2,
    subject: "CS",
    title: "Algorithms",
    noteType: "SUMMARY",
    language: "English",
    createdAt: Date.now() - 5000,
    updatedAt: Date.now() - 2000,
    content: "B".repeat(1800),
  });
  assert.ok(chunk0Json.length <= 4000);
  assert.ok(chunk1Json.length <= 4000);

  await assertSucceeds(
    memCol.doc("note_note1_p0").set({
      userId: ALICE_UID,
      key: "study_note_note1_p0",
      category: "learning",
      content: chunk0Json,
      isDeleted: false,
      clientUpdatedAtMs: Date.now() - 2000,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    memCol.doc("note_note1_p1").set({
      userId: ALICE_UID,
      key: "study_note_note1_p1",
      category: "learning",
      content: chunk1Json,
      isDeleted: false,
      clientUpdatedAtMs: Date.now() - 2000,
      createdAt: created,
      updatedAt: created,
    })
  );

  // 2. Oversized > 4000 char single-chunk note payload MUST be rejected by firestore.rules
  await assertFails(
    memCol.doc("note_too_big").set({
      userId: ALICE_UID,
      key: "study_note_too_big",
      category: "learning",
      content: "X".repeat(4001),
      isDeleted: false,
      clientUpdatedAtMs: Date.now() - 1000,
      createdAt: created,
      updatedAt: created,
    })
  );

  // 3. Safe soft-delete sync & restore (FieldValue.delete() removes deletedAt)
  await assertSucceeds(
    memCol.doc("note_note1_p0").update({
      isDeleted: true,
      deletedAt: updated,
      clientUpdatedAtMs: Date.now() - 1000,
      updatedAt: updated,
    })
  );
  await assertSucceeds(
    memCol.doc("note_note1_p0").update({
      content: chunk0Json,
      isDeleted: false,
      deletedAt: deleteField(),
      clientUpdatedAtMs: Date.now() - 500,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // 4. Conversations soft-delete/restore + immutable messages backup/restore
  const convRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("conversations")
    .doc("conv_backup_1");
  await assertSucceeds(
    convRef.set({
      userId: ALICE_UID,
      title: "Study Revision",
      isDeleted: false,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    convRef.update({
      isDeleted: true,
      deletedAt: updated,
      updatedAt: updated,
    })
  );
  await assertSucceeds(
    convRef.update({
      title: "Study Revision",
      isDeleted: false,
      deletedAt: deleteField(),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  const msgRef = convRef.collection("messages").doc("msg_backup_1");
  await assertSucceeds(
    msgRef.set({
      userId: ALICE_UID,
      conversationId: "conv_backup_1",
      role: "assistant",
      content: "Backed up answer",
      hasCreatorPhoto: false,
      createdAt: created,
    })
  );
  // Restore fetch succeeds for owner
  const fetchedMsgs = await assertSucceeds(convRef.collection("messages").get());
  assert.equal(fetchedMsgs.size, 1);
  // Message immutability enforced
  await assertFails(msgRef.update({ content: "Overwritten" }));

  // 5. Cross-user & Admin isolation strictly enforced on backup records
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("memory").get());
  await assertFails(bobDb.doc(convRef.path).get());
  await assertFails(bobDb.doc(msgRef.path).get());
  await assertFails(adminDb.collection("users").doc(ALICE_UID).collection("memory").doc("note_note1_p0").get());
  await assertFails(adminDb.doc(convRef.path).get());
  await assertFails(adminDb.doc(msgRef.path).get());
});

test("CloudBackupService restore cap: descending updatedAt ordering, multi-run restore beyond cap, immutable messages, and cross-user isolation", async () => {
  const aliceDb = testEnv
    .authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true })
    .firestore();
  const bobDb = testEnv
    .authenticatedContext(BOB_UID, { email: "bob@example.com", email_verified: true })
    .firestore();

  const baseMs = Date.now() - 10000;
  const convsCol = aliceDb.collection("users").doc(ALICE_UID).collection("conversations");

  const specs = [
    { id: "c_old", title: "Oldest", ts: new Date(baseMs) },
    { id: "c_mid", title: "Middle", ts: new Date(baseMs + 2000) },
    { id: "c_new", title: "Newest", ts: new Date(baseMs + 4000) },
  ];

  // Create out of order with immutable messages
  for (const s of [specs[0], specs[2], specs[1]]) {
    const ref = convsCol.doc(s.id);
    await assertSucceeds(
      ref.set({
        userId: ALICE_UID,
        title: s.title,
        isDeleted: false,
        createdAt: s.ts,
        updatedAt: s.ts,
      })
    );
    await assertSucceeds(
      ref.collection("messages").doc(`msg_${s.id}`).set({
        userId: ALICE_UID,
        conversationId: s.id,
        role: "user",
        content: `Hello from ${s.title}`,
        hasCreatorPhoto: false,
        createdAt: s.ts,
      })
    );
  }

  // Simulate CloudBackupService per-run cap = 1 across 3 consecutive restore runs (ordered newest-first)
  const fullSnap = await assertSucceeds(convsCol.get());
  const ordered = fullSnap.docs
    .map((d) => ({
      id: d.id,
      updatedAtMs: d.data().updatedAt.toMillis(),
    }))
    .sort((a, b) => b.updatedAtMs - a.updatedAtMs);

  assert.deepEqual(
    ordered.map((c) => c.id),
    ["c_new", "c_mid", "c_old"]
  );

  // Also confirm single-field orderBy('updatedAt', 'desc') works with zero custom composite index
  const indexedSnap = await assertSucceeds(convsCol.orderBy("updatedAt", "desc").get());
  assert.deepEqual(
    indexedSnap.docs.map((d) => d.id),
    ["c_new", "c_mid", "c_old"]
  );

  const restored = new Set();
  const deferredHistory = [];
  const cap = 1;
  for (let run = 0; run < 3; run++) {
    const pending = ordered.filter((c) => !restored.has(c.id));
    const batch = pending.slice(0, cap);
    deferredHistory.push(pending.length - batch.length);
    for (const item of batch) {
      const msgSnap = await assertSucceeds(convsCol.doc(item.id).collection("messages").get());
      assert.equal(msgSnap.size, 1);
      restored.add(item.id);
    }
  }
  assert.deepEqual(deferredHistory, [2, 1, 0]);
  assert.equal(restored.size, 3);

  // Messages remain immutable & Bob remains isolated
  await assertFails(
    convsCol.doc("c_new").collection("messages").doc("msg_c_new").update({ content: "Tamper" })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("conversations").get());
});


