// Profile photos chosen in ARVIO Web use the Android account format: a base64
// JPEG in profileAvatarImagesById, keyed by profile id, shown when the
// profile's avatarImageVersion is above 0.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { load, storage } = require('./load.cjs');

const same = (actual, expected) => assert.deepEqual(JSON.parse(JSON.stringify(actual)), expected);
const photo = load('lib/profilePhoto.ts');

test('a photo is cropped to its centred square', () => {
  same(photo.centredSquare(1920, 1080), { x: 420, y: 0, side: 1080 });
  same(photo.centredSquare(600, 900), { x: 0, y: 150, side: 600 });
  same(photo.centredSquare(500, 500), { x: 0, y: 0, side: 500 });
});

test('a photo is saved as bare base64, the form Android reads', () => {
  assert.equal(photo.base64FromDataUrl('data:image/jpeg;base64,/9j/AAA='), '/9j/AAA=');
  assert.equal(photo.base64FromDataUrl('data:,'), '', 'a browser that cannot encode JPEG gives no photo');
  assert.equal(photo.base64FromDataUrl('not a data url'), '');
});

test('a new photo always gets a newer version so other devices reload it', () => {
  assert.equal(photo.nextPhotoVersion(0, 1000), 1000);
  assert.equal(photo.nextPhotoVersion(undefined, 1000), 1000);
  assert.equal(photo.nextPhotoVersion(5000, 1000), 5001, 'a device clock behind the last version still moves forward');
});

test('the shown avatar uses a saved photo only while the profile asks for one', () => {
  const profiles = load('lib/profiles.ts');
  assert.equal(profiles.customAvatarSrc({ id: 'p1', avatarImageVersion: 7 }, { p1: '/9j/AAA=' }), 'data:image/jpeg;base64,/9j/AAA=');
  assert.equal(profiles.customAvatarSrc({ id: 'p1', avatarImageVersion: 0 }, { p1: '/9j/AAA=' }), null);
});

function setup(initial) {
  let stored = initial;
  const cloud = load('lib/cloud.ts', {
    './config': { config: { netlifyBackendUrl: 'https://backend.invalid', accountBackendUrl: 'https://backend.invalid' }, hasNetlifyBackendUrl: () => true, hasAccountBackend: () => true },
    './homeserver': { serializeHomeServerConnectionJson: () => '[]', parseHomeServerConnectionJson: () => [] },
    './iptv': load('lib/iptv.ts', { './http': {}, './storage': storage() }),
    './mediaImages': { tmdbImageUrl: () => '' },
    './http': {
      jsonRequest: async (_url, options) => {
        if (options?.method === 'POST') { stored = JSON.parse(options.body).payload; return { accepted: true }; }
        return { payload: structuredClone(stored) };
      }
    }
  });
  return { cloud, read: () => stored };
}
const auth = { session: { userId: 'u1', email: 'me@arvio.example', accessToken: 'test' }, isNetlifySession: true, accessToken: async () => 'test' };

test('saving a photo touches only that profile\'s image in the account', async () => {
  const { cloud, read } = setup({ profiles: [{ id: 'p1' }, { id: 'p2' }], profileAvatarImagesById: { p2: 'android-photo' } });
  await cloud.saveCloudAvatarImage(auth, 'p1', 'web-photo');
  same(read().profileAvatarImagesById, { p2: 'android-photo', p1: 'web-photo' });
  await cloud.saveCloudAvatarImage(auth, 'p1', null);
  same(read().profileAvatarImagesById, { p2: 'android-photo' });
  same(read().profiles, [{ id: 'p1' }, { id: 'p2' }]);
});

test('photos are chosen in the editor only on a self-hosted server', () => {
  const source = fs.readFileSync(path.join(__dirname, '../components/profile/ProfileDialog.tsx'), 'utf8');
  assert.match(source, /const canChoosePhoto = config\.selfHosted;/);
  assert.match(source, /type="file" accept="image\/\*"/);
});
