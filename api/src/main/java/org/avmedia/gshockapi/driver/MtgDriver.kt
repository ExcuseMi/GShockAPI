package org.avmedia.gshockapi.driver

import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.link.LinkState
import org.avmedia.gshockapi.model.Event

/**
 * The AnalogueProtocol family (MTG-B1000, MTG-B3000, MTG-B3100): the data file ([file], `mtg.json` in the library's
 * resources) for the basic settings (0x13), the time adjustment (0x11) and the one alarm (0x15), and code for what it
 * cannot say: the button tone (two bits in two bytes, [GmwDriver.ButtonTone]), the alarm rules of the old code (the
 * hourly chime bit is never read on these models, one_time never written on the first alarm), the number of world
 * cities and DST states per model (the model table's), and the parts that hand over to today's code on the link (the
 * time sync with its second dial, the time reads, reminders, battery level and temperature). These watches do not keep
 * the connection ([DataFile.keepsConnection] false).
 */
@RequiresApi(Build.VERSION_CODES.O)
class MtgDriver(file: DataFile) : DataDriver(file) {
    override fun frameSetting(key: String): FrameSetting? = if (key == GmwDriver.ButtonTone.key) GmwDriver.ButtonTone else super.frameSetting(key)

    /** A world city or DST state the model's time code never reads or writes (its count in the model table). */
    private fun outOfRange(conn: WatchConnection, key: Key<*>): DriverResult.Unsupported? {
        val info = WatchInfo.infoFor(conn.name)
        val i = key.id.substringAfterLast('.').toIntOrNull() ?: return null
        val known = when {
            key.id.startsWith(Keys.WORLD_CITIES + ".") -> (0 until info.worldCitiesCount).toList()
            key.id.startsWith(Keys.DST + ".") -> DST_STATES.take(info.dstCount)
            else -> return null
        }
        return if (i in known) null else DriverResult.Unsupported(key.id, "${DataFile.modelName(conn.name)} has ${Keys.capabilityOf(key.id)} $known")
    }

    override suspend fun <T : Any> get(conn: WatchConnection, key: Key<T>): DriverResult<T> {
        unsupported(key, conn)?.let { return it }
        outOfRange(conn, key)?.let { return it }
        // Time, home time, world cities, DST, battery level, the button: today's per-link calls ([LinkKeys]).
        LinkKeys.get(conn, key)?.let { return it }
        return when (key) {
            Keys.TEMPERATURE -> {
                val api = (conn as? LinkConnection ?: return LinkKeys.needsLink(key)).api
                LinkKeys.code(key) { api.getWatchTemperature() }
            }
            Keys.REMINDERS -> {
                val api = (conn as? LinkConnection ?: return LinkKeys.needsLink(key)).api
                LinkKeys.code(key) { api.getEventsFromWatch() }
            }
            // As the old decoder: the hourly chime bit is not read on these models (no hourly signal).
            Keys.ALARMS -> when (val r = super.get(conn, key)) {
                is DriverResult.Ok -> {
                    @Suppress("UNCHECKED_CAST")
                    DriverResult.Ok(asRead(r.value as List<AlarmSlot>) as T)
                }
                else -> r
            }
            else -> super.get(conn, key)
        }
    }

    override suspend fun <T : Any> set(conn: WatchConnection, key: Key<T>, value: T): DriverResult<Unit> {
        unsupported(key, conn)?.let { return it }
        // The time sync with the second dial: today's per-link call ([LinkKeys]).
        LinkKeys.set(conn, key, value)?.let { return it }
        return when (key) {
            // The data file's record, from a fresh read, with the old writer's "one time" rule.
            Keys.ALARMS -> {
                @Suppress("UNCHECKED_CAST")
                super.set(conn, key, H5600Driver.asWritten(value as List<AlarmSlot>) as T)
            }
            // Today's reminder writer (titles 0x30, times 0x31), not waited for, as today.
            Keys.REMINDERS -> {
                val api = (conn as? LinkConnection ?: return LinkKeys.needsLink(key)).api
                @Suppress("UNCHECKED_CAST")
                LinkKeys.code(key) { api.setEvents(ArrayList(value as List<Event>)) }
            }
            else -> super.set(conn, key, value)
        }
    }

    /** The connection changes, and on the link the button of each new connection. */
    override fun events(conn: WatchConnection): Flow<WatchEvent> {
        val link = conn as? LinkConnection ?: return super.events(conn)
        return merge(super.events(conn), conn.state.filter { it == LinkState.READY }.map { WatchEvent.ButtonPressed(link.button()) })
    }

    companion object {
        /** The DST states today's time code reads, in order: the first `dstCount` of them. */
        val DST_STATES = listOf(0, 2, 4)

        /** The alarms as the old decoder gives them on these models: never an hourly chime. */
        fun asRead(slots: List<AlarmSlot>): List<AlarmSlot> = slots.map { it.copy(hourlyChime = false) }
    }
}

/** The AnalogueProtocol family's code driver, for any file that names family "mtg". */
@RequiresApi(Build.VERSION_CODES.O)
class MtgFamily : DriverFamily {
    override val family: String = "mtg"

    override fun create(file: DataFile): WatchDriver = MtgDriver(file)
}
