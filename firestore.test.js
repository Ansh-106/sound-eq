const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_studio_123";
const BOB_UID = "bob_studio_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validSettingsPayload(uid, ts) {
  return {
    userId: uid,
    activeTarget: "bluetooth",
    aiAccessEnabled: true,
    cloudAiEnabled: true,
    clippingGuard: true,
    darkTheme: true,
    midShiftSensitivity: "Normal",
    userPinnedBassBoost: true,
    userPinnedVocalClarity: false,
    userPinnedTrebleAir: false,
    userPinnedSpeakerProtection: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validPresetPayload(uid, ts) {
  return {
    userId: uid,
    title: "Warm Vocal Studio",
    subtitle: "Studio Glue • Preamp -1.0 dB",
    bands: [2.0, 1.5, 0.5, -1.0, -0.5, 1.0, 2.2, 1.4, 0.8, 1.2],
    preampDb: -1.0,
    bassBoost: true,
    vocalClarity: true,
    trebleAir: false,
    speakerProtection: true,
    masterDspId: 0,
    betaDspId: 0,
    spatialMode: "binaural",
    spatialWidth: 1.24,
    stereoLayoutName: "1M Stereo: Vocal Center Lock",
    createdAt: ts,
    updatedAt: ts,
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

test("Unauthenticated user: denied read/write on settings and presets", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const ts = new Date(Date.now() - 1000);
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences").set(validSettingsPayload(ALICE_UID, ts)));
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("presets").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("presets").doc("user_1").set(validPresetPayload(ALICE_UID, ts)));
});

test("Authenticated owner: valid settings create, partial update, and ghost-field/future-ts rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const ref = aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences");

  await assertSucceeds(ref.set(validSettingsPayload(ALICE_UID, created)));
  await assertSucceeds(ref.get());
  await assertSucceeds(
    ref.update({
      darkTheme: false,
      userPinnedVocalClarity: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    ref.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field (Shadow Update test)
  await assertFails(
    ref.update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("future_doc").set(
      validSettingsPayload(ALICE_UID, new Date(Date.now() + 60000))
    )
  );
});

test("Authenticated owner: valid preset create, list, update, delete, and schema/bounds checks", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const presetRef = aliceDb.collection("users").doc(ALICE_UID).collection("presets").doc("user_1001");

  await assertSucceeds(presetRef.set(validPresetPayload(ALICE_UID, created)));
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("presets").get());
  await assertSucceeds(
    presetRef.update({
      title: "Updated Vocal Studio",
      preampDb: -1.4,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(presetRef.delete());

  // Reject extra @DocumentId 'id' field in create payload
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("presets").doc("user_bad_id").set({
      ...validPresetPayload(ALICE_UID, created),
      id: "user_bad_id",
    })
  );

  // Reject out-of-range preampDb (> 0.0 dB)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("presets").doc("user_bad_preamp").set({
      ...validPresetPayload(ALICE_UID, created),
      preampDb: 4.5,
    })
  );

  // Reject wrong bands count
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("presets").doc("user_bad_bands").set({
      ...validPresetPayload(ALICE_UID, created),
      bands: [1.0, 2.0],
    })
  );
});

test("Cross-user isolation: Bob cannot read, list, update, or delete Alice's settings or presets", async () => {
  const created = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ALICE_UID).collection("settings").doc("preferences").set(validSettingsPayload(ALICE_UID, created));
    await db.collection("users").doc(ALICE_UID).collection("presets").doc("user_1001").set(validPresetPayload(ALICE_UID, created));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences").update({ darkTheme: false, updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("presets").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("presets").doc("user_1001").delete());
});
