package org.avmedia.gshockapi

import org.avmedia.gshockapi.casio.NotificationSender

/** What one turn on a watch's line of notifications can send ([WatchApi.notificationTurn]). */
interface NotificationTurn {
    /**
     * [notification] under its own id (not 0). [deleteFirst]: its delete frame goes just before it, for one the watch
     * may have already on this link.
     */
    suspend fun put(notification: AppNotification, deleteFirst: Boolean): NotificationSender.Outcome

    /**
     * [put], then [notification] marked as read ([markRead]) [floorMs] behind it with no read or setting between, so the
     * watch's message icon is on only for a moment. The next one asked at once goes [floorMs] after it, before the reads
     * that wait: the caller waits for nothing. One that takes several writes ([isLong]) is put and marked apart.
     */
    suspend fun putRead(notification: AppNotification, deleteFirst: Boolean, floorMs: Long): ReadPut {
        val put = put(notification, deleteFirst)
        if (put == NotificationSender.Outcome.SENT) kotlinx.coroutines.delay(floorMs)
        return ReadPut(put, if (put == NotificationSender.Outcome.SENT) markRead(notification) else NotificationSender.Outcome.EMPTY)
    }

    /** What came of [putRead]: of the message itself and of its mark (EMPTY: not tried). */
    data class ReadPut(val put: NotificationSender.Outcome, val mark: NotificationSender.Outcome)

    /** Whether [notification] takes more than one write, with the watch's 2 s between them. */
    fun isLong(notification: AppNotification): Boolean = false

    /** The delete frames of [ids], back to back; one the watch does not have changes nothing. The first that fails ends them. */
    suspend fun delete(ids: List<Int>): NotificationSender.Outcome

    /** [notification], which the watch has under its id, as read ([WatchApi.markAppNotificationRead]). */
    suspend fun markRead(notification: AppNotification): NotificationSender.Outcome
}
