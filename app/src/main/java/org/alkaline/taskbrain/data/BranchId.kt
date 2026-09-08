package org.alkaline.taskbrain.data

import java.security.SecureRandom

/**
 * Branch-id allocation.
 *
 * Every line — including one the user just typed and hasn't saved — carries a
 * REAL Firestore doc id from the moment it's created. Firestore doc ids are
 * client-generated (no round-trip), so we mint one locally and hand it to the
 * line immediately; the save path writes the doc under that id (creating it if
 * it doesn't exist yet — see `NoteRepository.saveNote`, the userId/createdAt
 * stamp when the doc is absent).
 *
 * "Is this line new / not yet persisted?" is answered by the editor's
 * `savedBranchIds` set (ids it loaded or saved), NOT by an in-band id marker.
 *
 * The generator matches Firestore's own auto-id shape (20 chars from a 62-symbol
 * alphabet) so ids are indistinguishable from server-minted ones and share the
 * same ~62^20 collision space. It uses no Firestore instance, so it works
 * offline and in unit tests.
 */
object BranchId {
    private const val ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private const val LENGTH = 20
    private val random = SecureRandom()

    /** Mint a fresh, real Firestore-compatible branch (doc) id. */
    fun allocate(): String = buildString(LENGTH) {
        repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }
}
