package com.fahadali.oneos.guest

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.io.IOException

/**
 * Quick Settings tile "Share logs" (docs/guest-live-spec.md section 2.2): asks the session's agent for the short
 * logs from here, the service itself, so it still works when the home screen is the thing that broke; then
 * [ShareLogsActivity] follows the job and shares the zip. Unavailable in a session without the agent.
 */
class LogsTileService : TileService() {

    override fun onStartListening() {
        qsTile?.apply {
            val offered = GuestAgent.logsOffered()
            state = if (offered) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            label = getString(R.string.share_logs_title)
            subtitle = getString(if (offered && ShareLogs.job(this@LogsTileService).running) R.string.share_logs_tile_busy else R.string.tile_subtitle)
            updateTile()
        }
    }

    override fun onClick() {
        if (!GuestAgent.logsOffered()) return
        // After the unlock: logs are not collected for a locked phone.
        if (isLocked) unlockAndRun { ask() } else ask()
    }

    private fun ask() {
        val intent = Intent(this, ShareLogsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // One job at a time: a running one is followed, not asked for again.
        if (!ShareLogs.job(this).running) {
            try {
                ShareLogs.start(this, GuestAgent.Mode.SHORT)
            } catch (_: ShareLogs.NotReady) {
                intent.putExtra(ShareLogsActivity.EXTRA_ERROR, getString(R.string.share_logs_not_ready))
            } catch (e: IOException) {
                intent.putExtra(ShareLogsActivity.EXTRA_ERROR, getString(R.string.share_logs_request_failed, e.message ?: e.javaClass.simpleName))
            }
        }
        intent.putExtra(ShareLogsActivity.EXTRA_FOLLOW, true)
        open(intent)
    }

    private fun open(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+: the Intent overload throws for apps that target 34 or later.
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            collapseBefore14(intent)
        }
    }

    /** Android 12 and 13 (minSdk 31) have only the Intent overload. */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun collapseBefore14(intent: Intent) = startActivityAndCollapse(intent)
}
