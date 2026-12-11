import test, { before, after, beforeEach } from 'node:test';
import fs from 'node:fs';
import {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails
} from '@firebase/rules-unit-testing';
import {
  doc,
  getDoc,
  setDoc,
  updateDoc,
  deleteDoc,
  collection,
  query,
  where,
  getDocs,
  serverTimestamp
} from 'firebase/firestore';

const PROJECT_ID = 'gen-lang-client-0505341935';
const DATABASE_ID = 'ai-studio-android-nillbook-103c8d72-bd27-4bca-a465-810566d5b28a';
const EMULATOR_HOST = '127.0.0.1';
const EMULATOR_PORT = 8085;

let testEnv;

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules: fs.readFileSync('firestore.rules', 'utf8'),
      host: EMULATOR_HOST,
      port: EMULATOR_PORT
    }
  });
});

beforeEach(async () => {
  await testEnv.clearFirestore();
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

test('Unauthenticated reads and writes are denied everywhere', async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore(DATABASE_ID);
  await assertFails(getDoc(doc(unauthDb, 'users', 'alice')));
  await assertFails(getDocs(collection(unauthDb, 'directory_entries')));
  await assertFails(getDocs(collection(unauthDb, 'encrypted_relay')));
  await assertFails(setDoc(doc(unauthDb, 'users', 'alice'), {
    userId: 'alice',
    name: 'Alice',
    phone: '+8801700000000',
    showNumberPublic: false,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp()
  }));
});

test('Users collection isolates private PII to owner only', async () => {
  const aliceDb = testEnv.authenticatedContext('alice').firestore(DATABASE_ID);
  const bobDb = testEnv.authenticatedContext('bob').firestore(DATABASE_ID);

  await assertSucceeds(setDoc(doc(aliceDb, 'users', 'alice'), {
    userId: 'alice',
    name: 'Alice',
    email: 'alice@example.com',
    phone: '+8801711111111',
    showNumberPublic: false,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp()
  }));

  await assertSucceeds(getDoc(doc(aliceDb, 'users', 'alice')));
  await assertFails(getDoc(doc(bobDb, 'users', 'alice')));
  await assertFails(getDocs(collection(bobDb, 'users')));
});

test('Directory entries allow signed-in lookup and restrict writes to owner', async () => {
  const aliceDb = testEnv.authenticatedContext('alice').firestore(DATABASE_ID);
  const bobDb = testEnv.authenticatedContext('bob').firestore(DATABASE_ID);

  await assertSucceeds(setDoc(doc(aliceDb, 'directory_entries', 'alice'), {
    userId: 'alice',
    name: 'Alice',
    phone: '+8801711111111',
    publicKeyBase64: 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEtest',
    showNumberPublic: true,
    presence: 'ONLINE',
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp()
  }));

  await assertSucceeds(getDocs(query(collection(bobDb, 'directory_entries'), where('phone', '==', '+8801711111111'))));
  await assertFails(updateDoc(doc(bobDb, 'directory_entries', 'alice'), { name: 'Hacked', updatedAt: serverTimestamp() }));
});

test('Encrypted relay queue permits sender create and recipient read/delete only', async () => {
  const aliceDb = testEnv.authenticatedContext('alice').firestore(DATABASE_ID);
  const bobDb = testEnv.authenticatedContext('bob').firestore(DATABASE_ID);
  const eveDb = testEnv.authenticatedContext('eve').firestore(DATABASE_ID);

  await assertSucceeds(setDoc(doc(aliceDb, 'encrypted_relay', 'relay_1'), {
    senderId: 'alice',
    senderPhone: '+8801711111111',
    recipientUid: 'bob',
    recipientPhone: '+8801722222222',
    senderPublicKeyBase64: 'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEsender',
    ivBase64: 'YWJjZGVmZ2hpamts',
    ciphertextBase64: 'Y2lwaGVydGV4dHBheWxvYWQ=',
    expiresAtEpochMs: Date.now() + 7 * 24 * 60 * 60 * 1000,
    createdAt: serverTimestamp()
  }));

  await assertFails(getDocs(query(collection(eveDb, 'encrypted_relay'), where('recipientUid', '==', 'bob'))));
  await assertSucceeds(getDocs(query(collection(bobDb, 'encrypted_relay'), where('recipientUid', '==', 'bob'))));
  await assertFails(deleteDoc(doc(eveDb, 'encrypted_relay', 'relay_1')));
  await assertSucceeds(deleteDoc(doc(bobDb, 'encrypted_relay', 'relay_1')));
});

test('Online call signaling & audio chunks permit only caller and callee participants', async () => {
  const aliceDb = testEnv.authenticatedContext('alice').firestore(DATABASE_ID);
  const bobDb = testEnv.authenticatedContext('bob').firestore(DATABASE_ID);
  const eveDb = testEnv.authenticatedContext('eve').firestore(DATABASE_ID);

  await assertSucceeds(setDoc(doc(aliceDb, 'online_calls', 'call_1'), {
    callerId: 'alice',
    callerName: 'Alice',
    callerPhone: '+8801711111111',
    calleeId: 'bob',
    calleeName: 'Bob',
    calleePhone: '+8801722222222',
    mode: 'INTERNET_AUDIO',
    status: 'CALLING',
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp()
  }));

  await assertFails(getDocs(query(collection(eveDb, 'online_calls'), where('calleeId', '==', 'bob'))));
  await assertSucceeds(getDocs(query(collection(bobDb, 'online_calls'), where('calleeId', '==', 'bob'))));
  await assertFails(updateDoc(doc(eveDb, 'online_calls', 'call_1'), { status: 'ACCEPTED', updatedAt: serverTimestamp() }));
  await assertFails(updateDoc(doc(aliceDb, 'online_calls', 'call_1'), { status: 'RINGING', updatedAt: serverTimestamp() }));
  await assertSucceeds(updateDoc(doc(bobDb, 'online_calls', 'call_1'), { status: 'RINGING', updatedAt: serverTimestamp() }));
  await assertSucceeds(updateDoc(doc(bobDb, 'online_calls', 'call_1'), { status: 'ACCEPTED', updatedAt: serverTimestamp() }));

  await assertSucceeds(setDoc(doc(aliceDb, 'online_calls', 'call_1', 'audio_chunks', 'chunk_1'), {
    senderId: 'alice',
    recipientUid: 'bob',
    seq: 1,
    audioBase64: 'UklGRg==',
    createdAt: serverTimestamp()
  }));
  await assertFails(getDocs(query(collection(eveDb, 'online_calls', 'call_1', 'audio_chunks'), where('recipientUid', '==', 'bob'))));
  await assertSucceeds(getDocs(query(collection(bobDb, 'online_calls', 'call_1', 'audio_chunks'), where('recipientUid', '==', 'bob'))));
  await assertSucceeds(deleteDoc(doc(bobDb, 'online_calls', 'call_1', 'audio_chunks', 'chunk_1')));
});

