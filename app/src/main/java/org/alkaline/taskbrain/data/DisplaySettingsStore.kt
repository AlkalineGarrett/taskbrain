package org.alkaline.taskbrain.data

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

const val DEFAULT_DEVICE = "default"
const val DISPLAY_DEFAULT = "_defaults"
fun currentDeviceId(): String = DEFAULT_DEVICE
enum class CollapsibleBand(val key: String) { Future("future"), Hidden("hidden"), Completed("completed") }
enum class BandState(val key: String) { Expanded("expanded"), Collapsed("collapsed") }
typealias DisplaySettings = Map<String, Map<String, String>>

fun resolveBand(device: DisplaySettings, baseline: DisplaySettings, ancestors: List<String>, band: CollapsibleBand, legacyShowCompleted: Boolean = true): BandState {
    for (id in ancestors + DISPLAY_DEFAULT) {
        val value = device[id]?.get(band.key) ?: baseline[id]?.get(band.key)
        BandState.entries.find { it.key == value }?.let { return it }
    }
    return if (band == CollapsibleBand.Hidden || (band == CollapsibleBand.Completed && !legacyShowCompleted)) BandState.Collapsed else BandState.Expanded
}

/** Per-user context slices; dormant branch entries are deliberately retained. */
object DisplaySettingsStore : SessionScoped {
    init { SignedInSession.register(this) }
    override fun endSession() = clear()

    private var epoch = 0
    private var db: FirebaseFirestore? = null
    private var uid: String? = null
    private val slices = mutableMapOf<Pair<String, String>, DisplaySettings>()
    private val pending = mutableMapOf<Triple<String, String, String>, Pair<Any, String>>()
    private val listeners = mutableMapOf<Pair<String, String>, ListenerRegistration>()
    private val contexts = mutableMapOf<String, Int>()
    private val seeding = mutableSetOf<String>()
    private val _version = MutableStateFlow(0)
    val version = _version.asStateFlow()
    var error: String? = null
        private set
    private fun emit() { _version.value++ }
    fun start(database: FirebaseFirestore, userId: String) {
        if (uid != userId) { clear(); uid = userId }
        db = database
        contexts.keys.toList().forEach(::listen)
        emit()
    }
    fun clear() {
        epoch++; error = null
        listeners.values.forEach { it.remove() }; listeners.clear()
        slices.clear(); pending.clear(); seeding.clear(); db = null; uid = null; emit()
    }
    private fun ref(context: String, device: String) = requireNotNull(db).collection("users").document(requireNotNull(uid))
        .collection("displaySettings").document(device).collection("contexts").document(context)
    fun subscribe(context: String): () -> Unit {
        contexts[context] = (contexts[context] ?: 0) + 1
        listen(context)
        return {
            val count = (contexts[context] ?: 1) - 1
            if (count > 0) contexts[context] = count else {
                contexts.remove(context)
                setOf(currentDeviceId(), DEFAULT_DEVICE).forEach { listeners.remove(it to context)?.remove() }
            }
        }
    }
    private fun listen(context: String) {
        if (db == null || uid == null || context.isEmpty()) return
        for (device in setOf(currentDeviceId(), DEFAULT_DEVICE)) {
            val key = device to context
            if (key in listeners) continue
            val generation = epoch
            listeners[key] = ref(context, device).addSnapshotListenerRecorded("displaySettings.listen", MetadataChanges.INCLUDE) { snapshot, failure ->
                if (failure != null) { if (generation == epoch) { error = failure.message; emit() }; return@addSnapshotListenerRecorded }
                if (snapshot == null) return@addSnapshotListenerRecorded
                val local = snapshot.metadata.hasPendingWrites()
                if (!local && generation == epoch) {
                    slices[key] = snapshot.data.orEmpty().mapNotNull { (id, fields) ->
                        (fields as? Map<*, *>)?.let { id to it.entries.mapNotNull { field ->
                            val name = field.key as? String; val value = field.value as? String
                            if (name != null && value != null) name to value else null
                        }.toMap() }
                    }.toMap()
                    emit()
                }
            }
        }
    }
    private fun slice(context: String, device: String): DisplaySettings {
        val result = slices[device to context].orEmpty().toMutableMap()
        if (device == currentDeviceId()) pending.forEach { (key, value) ->
            if (key.first == context) result[key.second] = result[key.second].orEmpty() + (key.third to value.second)
        }
        return result
    }
    fun resolve(context: String, ancestors: List<String>, band: CollapsibleBand, legacy: Boolean = true) =
        resolveBand(slice(context, currentDeviceId()), slice(context, DEFAULT_DEVICE), ancestors, band, legacy)
    suspend fun set(context: String, parent: String, band: CollapsibleBand, value: BandState) {
        val generation = epoch
        val device = currentDeviceId()
        val ref = ref(context, device)
        val key = Triple(context, parent, band.key)
        val token = Any()
        pending[key] = token to value.key; error = null; emit()
        try {
            ref.setRecorded("displaySettings.set", mapOf(parent to mapOf(band.key to value.key)), SetOptions.merge())
            if (generation != epoch) return
            val sliceKey = device to context
            val old = slices[sliceKey].orEmpty()
            slices[sliceKey] = old + (parent to (old[parent].orEmpty() + (band.key to value.key)))
        } catch (e: Exception) { if (generation == epoch) error = e.message; throw e }
        finally { if (generation == epoch) { if (pending[key]?.first === token) pending.remove(key); emit() } }
    }
    /**
     * The note menu: clear every parent's setting for [band] in this context, then set the context
     * default. Without the clear, a chevron setting on the note itself (a top-level band) or on any
     * parent outranks the default and the menu appears to do nothing (docs/band-collapse-settings.md).
     */
    suspend fun resetBand(context: String, band: CollapsibleBand, value: BandState) {
        val generation = epoch
        for (device in setOf(currentDeviceId(), DEFAULT_DEVICE)) {
            val sliceKey = device to context
            val before = slices[sliceKey].orEmpty()
            val pendingParents = if (device == currentDeviceId()) pending.keys.filter { it.first == context && it.third == band.key }.map { it.second } else emptyList()
            val parents = (before.filter { (id, fields) -> id != DISPLAY_DEFAULT && band.key in fields }.keys + pendingParents)
                .filter { it != DISPLAY_DEFAULT }.toSet()
            if (parents.isEmpty()) continue
            slices[sliceKey] = before.mapValues { (id, fields) -> if (id in parents) fields - band.key else fields }
            pending.keys.removeAll { it.first == context && it.third == band.key && it.second in parents }
            emit()
            try {
                ref(context, device).setRecorded(
                    "displaySettings.resetBand",
                    parents.associateWith { mapOf(band.key to FieldValue.delete()) },
                    SetOptions.merge(),
                )
            } catch (e: Exception) {
                if (generation == epoch) { slices[sliceKey] = before; error = e.message; emit() }
                throw e
            }
        }
        set(context, DISPLAY_DEFAULT, band, value)
    }
    suspend fun seed(context: String, legacy: Boolean) {
        if (db == null || uid == null || context.isEmpty() || context in seeding || slice(context, DEFAULT_DEVICE)[DISPLAY_DEFAULT]?.get("completed") != null) return
        seeding.add(context)
        val generation = epoch
        val ref = ref(context, DEFAULT_DEVICE)
        try {
            val completed = requireNotNull(db).runTransactionRecorded("displaySettings.seed") { transaction ->
                val snapshot = transaction.get(ref)
                val existing = (snapshot.data?.get(DISPLAY_DEFAULT) as? Map<*, *>)?.get("completed") as? String
                if (existing == null) {
                    transaction.set(ref, mapOf(DISPLAY_DEFAULT to mapOf("completed" to if (legacy) "expanded" else "collapsed")), SetOptions.merge())
                }
                existing ?: if (legacy) "expanded" else "collapsed"
            }
            if (generation == epoch) {
                val key = DEFAULT_DEVICE to context
                val old = slices[key].orEmpty()
                slices[key] = old + (DISPLAY_DEFAULT to (old[DISPLAY_DEFAULT].orEmpty() + ("completed" to completed)))
                emit()
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { if (generation == epoch) error = e.message }
        finally { if (generation == epoch) seeding.remove(context) }
    }
}
