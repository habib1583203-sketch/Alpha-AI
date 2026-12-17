const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("memory").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_1")
      .set({
        userId: ALICE_UID,
        key: "preferred_name",
        category: "preferred_name",
        content: "Jani",
        isDeleted: false,
        clientUpdatedAtMs: Date.now(),
        createdAt: new Date(Date.now() - 1000),
        updatedAt: new Date(Date.now() - 1000),
      })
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

  // Partial update allowed fields only
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredName: "Alice J",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Shadow update with ghost field rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Cross-user PII read rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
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

  // Create matching Kotlin MemorySyncService payload (NO @DocumentId `id` field)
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

  // Summary category memory also succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_summary_1")
      .set({
        userId: ALICE_UID,
        key: "session_summary_1",
        category: "summary",
        content: "Recent session focus: Built Alpha AI offline engine",
        isDeleted: false,
        clientUpdatedAtMs: Date.now(),
        createdAt: created,
        updatedAt: created,
      })
  );

  // List own memory subcollection succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("memory").get()
  );

  // Soft delete update succeeds
  await assertSucceeds(
    memRef.update({
      isDeleted: true,
      deletedAt: new Date(Date.now() - 1000),
      clientUpdatedAtMs: Date.now(),
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject future timestamp spoofing
  await assertFails(
    memRef.update({
      content: "Tampered",
      clientUpdatedAtMs: Date.now(),
      updatedAt: new Date(Date.now() + 120000),
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    memRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Reject invalid category
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_bad_cat")
      .set({
        userId: ALICE_UID,
        key: "k1",
        category: "admin_override",
        content: "Bad",
        isDeleted: false,
        clientUpdatedAtMs: Date.now(),
        createdAt: created,
        updatedAt: created,
      })
  );

  // Reject extra `id` field
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_extra_id")
      .set({
        id: "mem_extra_id",
        userId: ALICE_UID,
        key: "k2",
        category: "fact",
        content: "Has forbidden id",
        isDeleted: false,
        clientUpdatedAtMs: Date.now(),
        createdAt: created,
        updatedAt: created,
      })
  );

  // Bob cannot read, list, create under Alice, or delete Alice's memory
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("memory").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_1")
      .get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_1")
      .delete()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memory")
      .doc("mem_spoof")
      .set({
        userId: BOB_UID,
        key: "spoof",
        category: "fact",
        content: "Cross user write",
        isDeleted: false,
        clientUpdatedAtMs: Date.now(),
        createdAt: created,
        updatedAt: created,
      })
  );
});

test("Global safety net blocks arbitrary root collections", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("public_notes").doc("doc_1").get());
  await assertFails(
    aliceDb.collection("public_notes").doc("doc_1").set({ text: "nope" })
  );
});

test("Authenticated owner: Conversations and Messages CRUD, immutability, and cross-user isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);

  const convRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("conversations")
    .doc("conv_1");

  // 1. Create conversation succeeds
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

  // 2. Create message under existing conversation succeeds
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

  // 3. Message update is strictly forbidden (immutable chat log)
  await assertFails(
    msgRef.update({
      content: "Tampered message",
    })
  );

  // 4. Invalid message role rejected
  await assertFails(
    convRef.collection("messages").doc("msg_bad_role").set({
      userId: ALICE_UID,
      conversationId: "conv_1",
      role: "admin",
      content: "Invalid role privilege escalation attempt",
      hasCreatorPhoto: false,
      createdAt: now,
    })
  );

  // 5. Message without parent conversation fails exists() check
  const orphanMsgRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("conversations")
    .doc("non_existent_conv")
    .collection("messages")
    .doc("msg_orphan");

  await assertFails(
    orphanMsgRef.set({
      userId: ALICE_UID,
      conversationId: "non_existent_conv",
      role: "user",
      content: "Orphan message",
      hasCreatorPhoto: false,
      createdAt: now,
    })
  );

  // 6. Bob cannot access Alice's conversations or messages
  await assertFails(bobDb.doc(convRef.path).get());
  await assertFails(bobDb.doc(msgRef.path).get());
});

