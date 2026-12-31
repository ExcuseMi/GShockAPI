package org.avmedia.gshockapi.casio

/**
 * Whether the log line of each notification frame also has the frame itself, its words left out
 * ([org.avmedia.gshockapi.io.AppNotificationIOFunctional.withoutWords]), so it can be made again. Off unless the app
 * turns it on, for its testing build; for every link.
 */
object NotificationFrameLog {
    @Volatile var on = false
}
