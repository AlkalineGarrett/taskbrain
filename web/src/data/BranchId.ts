/**
 * Branch-id allocation.
 *
 * Every line — including one the user just typed and hasn't saved — carries a
 * REAL Firestore doc id from the moment it's created. Firestore doc ids are
 * client-generated (no round-trip), so we can mint one locally and hand it to
 * the line immediately; the save path writes the doc under that id (creating it
 * if it doesn't exist yet — see `NoteRepository.saveNote`, the userId/createdAt
 * stamp when `getBranch(id) == null`).
 *
 * This replaces the old sentinel scheme (`@typed_…` placeholders resolved to
 * real ids at save time). Pre-allocation removes the temp-id lifecycle entirely:
 * no null-vs-new ambiguity (the type is a non-nullable string), no post-save
 * remap, and — critically — `.text` and `.lines` in NoteStore stay in lockstep
 * on the optimistic push (a new line no longer forces the text-only fallback
 * that made `.lines` lag; see docs/note-types.md "D6").
 *
 * "Is this line new / not yet persisted?" is answered by doc-existence
 * (`noteStore.getBranch(id) == null`), the actual truth, rather than by an
 * in-band id marker.
 *
 * The generator matches Firestore's own auto-id shape (20 chars from a 62-symbol
 * alphabet) so ids are indistinguishable from server-minted ones and share the
 * same ~62^20 collision space. It uses no Firestore instance, so it works
 * offline and in unit tests.
 */

const AUTO_ID_ALPHABET =
  'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
const AUTO_ID_LENGTH = 20

/** Mint a fresh, real Firestore-compatible branch (doc) id. */
export function allocateBranchId(): string {
  const alphabetLength = AUTO_ID_ALPHABET.length
  let id = ''
  const bytes = randomBytes(AUTO_ID_LENGTH)
  for (let i = 0; i < AUTO_ID_LENGTH; i++) {
    id += AUTO_ID_ALPHABET.charAt(bytes[i]! % alphabetLength)
  }
  return id
}

function randomBytes(length: number): Uint8Array {
  const buf = new Uint8Array(length)
  const c = (globalThis as { crypto?: Crypto }).crypto
  if (c?.getRandomValues) {
    c.getRandomValues(buf)
  } else {
    // jsdom/older-runtime fallback; ids are app-internal, non-security-critical.
    for (let i = 0; i < length; i++) buf[i] = Math.floor(Math.random() * 256)
  }
  return buf
}
