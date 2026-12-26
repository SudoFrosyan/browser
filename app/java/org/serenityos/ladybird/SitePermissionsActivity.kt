package org.serenityos.ladybird

class SitePermissionsActivity : ScreenActivity() {
    override val heading = "Разрешения сайтов"
    // Движок применяет изменения не мгновенно, поэтому список перечитывается сам.
    override val refreshMillis = 700L

    override fun rows(): List<Row> = browser.sitePermissionDecisions().sortedBy { it.origin }.map { decision ->
        val name = when (decision.permission) {
            "camera" -> "Камера"
            "microphone" -> "Микрофон"
            "geolocation" -> "Местоположение"
            "notifications" -> "Уведомления"
            else -> decision.permission
        }
        val state = if (decision.value == "block") "запрещено" else "разрешено"
        Row(decision.origin.substringAfter("://"), "$name: $state. Нажми, чтобы поменять", open = {
            val next = if (decision.value == "block") "allow" else "block"
            browser.setSitePermission(decision.origin, decision.permission, next)
        }, remove = { browser.setSitePermission(decision.origin, decision.permission, "") })
    }
}
