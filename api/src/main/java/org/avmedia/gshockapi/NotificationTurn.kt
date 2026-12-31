package org.avmedia.gshockapi

import org.avmedia.gshockapi.casio.NotificationSender

/** What one turn on a watch's line of notifications can send ([WatchApi.notificationTurn]). */
interface NotificationTurn {
    /**
     * [notification] under its own id (not 0). [deleteFirst]: its delete frame goes just before it, for one the watch
     * may have already on this link.
     */
    suspend fun put(notification: AppNotification, deleteFirst: Boolean): NotificationSender.Outcome

    /** Whether [notification] takes more than one write, with the watch's 2 s between them. */
    fun isLong(notification: AppNotification): Boolean = false

    /** [notification], which the watch has under its id, as read ([WatchApi.markAppNotificationRead]). */
    suspend fun markRead(notification: AppNotification): NotificationSender.Outcome
}
