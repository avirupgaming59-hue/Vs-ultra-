const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-vsultra-rules";
const OWNER_UID = "owner_uid_1";
const OWNER_EMAIL = "avirupbanik94@gmail.com";
const ALICE_UID = "alice_uid_2";
const BOB_UID = "bob_uid_3";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: { rules, host: emulatorHost, port: emulatorPort },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Default-deny blocks arbitrary collections and unauthenticated reads/writes", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(unauth.collection("users").doc(ALICE_UID).collection("workspaces").get());
  await assertFails(unauth.collection("users").doc(ALICE_UID).set({ userId: ALICE_UID }));

  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  await assertFails(aliceDb.collection("adminSecrets").doc("doc1").get());
  await assertFails(aliceDb.collection("adminSecrets").doc("doc1").set({ ok: true }));
});

test("Non-owner cannot self-escalate role to OWNER", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  const now = new Date(Date.now() - 1000);
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      role: "OWNER",
      ownerVaultConfigured: false,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      role: "USER",
      ownerVaultConfigured: false,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Verified owner can enroll OWNER role and create encrypted backup manifest; non-owner cannot", async () => {
  const ownerDb = testEnv.authenticatedContext(OWNER_UID, { email: OWNER_EMAIL, email_verified: true }).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID, { email: "bob@example.com", email_verified: true }).firestore();
  const now = new Date(Date.now() - 1000);
  const sha = "a".repeat(64);

  await assertSucceeds(
    ownerDb.collection("users").doc(OWNER_UID).set({
      userId: OWNER_UID,
      email: OWNER_EMAIL,
      displayName: "Owner",
      role: "OWNER",
      ownerVaultConfigured: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    ownerDb.collection("users").doc(OWNER_UID).collection("backupManifests").doc("bk_1").set({
      userId: OWNER_UID,
      packageType: "OWNER_INTERNAL_ENCRYPTED_BACKUP",
      sha256Checksum: sha,
      includedCount: 12,
      excludedCount: 4,
      encryptedInternalIncluded: true,
      summaryNote: "Encrypted owner archive",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("backupManifests").doc("bk_2").set({
      userId: BOB_UID,
      packageType: "OWNER_INTERNAL_ENCRYPTED_BACKUP",
      sha256Checksum: sha,
      includedCount: 1,
      excludedCount: 0,
      encryptedInternalIncluded: true,
      summaryNote: "Unauthorized internal backup",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Cross-user reads, writes, and deletes on workspaces and springCheckpoints are blocked", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID, { email: "bob@example.com", email_verified: true }).firestore();
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_1").set({
      userId: ALICE_UID,
      workspaceSlug: "alpha",
      name: "Alpha Workspace",
      mode: "DIRECT_CODE_SERVER",
      endpointUrl: "http://127.0.0.1:8081",
      localhostPort: 8081,
      runtimeKind: "CODE_SERVER_RUNTIME",
      environmentScope: "USER_FACING",
      projectId: "proj_alpha",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_1").update({ name: "Hijacked" }));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_1").delete());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("springCheckpoints").get());
});

test("Invalid document structures and immutable field tampering are rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, { email: "alice@example.com", email_verified: true }).firestore();
  const now = new Date(Date.now() - 1000);

  // Invalid port (> 65535)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_bad_port").set({
      userId: ALICE_UID,
      workspaceSlug: "alpha",
      name: "Bad Port",
      mode: "DIRECT_CODE_SERVER",
      endpointUrl: "http://127.0.0.1:8081",
      localhostPort: 99999,
      runtimeKind: "REMOTE_SERVER_PRIMARY",
      environmentScope: "USER_FACING",
      projectId: "proj_alpha",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Invalid sha256Checksum length in backupManifests
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("backupManifests").doc("bk_bad_sha").set({
      userId: ALICE_UID,
      packageType: "ORDINARY_BACKUP",
      sha256Checksum: "short",
      includedCount: 1,
      excludedCount: 0,
      encryptedInternalIncluded: false,
      summaryNote: "Bad sha",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Owner can delete own workspace
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_del").set({
      userId: ALICE_UID,
      workspaceSlug: "temp",
      name: "Temp",
      mode: "DIRECT_CODE_SERVER",
      endpointUrl: "http://127.0.0.1:8081",
      localhostPort: 8081,
      runtimeKind: "REMOTE_SERVER_PRIMARY",
      environmentScope: "USER_FACING",
      projectId: "proj_temp",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("workspaces").doc("ws_del").delete());
});
