package pl.ekim.fm1_flasher

internal data class JukeboxColors(
    val text: Int,
    val secondary: Int,
    val keyText: Int,
    val panel: Int,
    val key: Int,
    val shadow: Int,
    val footer: Int,
    val keyDetail: Int,
    val keyDisabled: Int,
    val keySelected: Int,
    val keyPressed: Int,
    val progressActive: Int,
    val progressCompleted: Int,
    val themeIcon: Int,
    val accent: Int,
) {
    companion object {
        val Light = JukeboxColors(
            text = 0xffffefd1.toInt(),
            secondary = 0xffead3b4.toInt(),
            keyText = 0xff3f291f.toInt(),
            panel = 0xff593a2a.toInt(),
            key = 0xffe8cda5.toInt(),
            shadow = 0xff493024.toInt(),
            footer = 0xff503428.toInt(),
            keyDetail = 0xff704f3a.toInt(),
            keyDisabled = 0xff856f60.toInt(),
            keySelected = 0xffdfad77.toInt(),
            keyPressed = 0x307e5432,
            progressActive = 0xffffefd1.toInt(),
            progressCompleted = 0xffc9a988.toInt(),
            themeIcon = 0xff805734.toInt(),
            accent = 0xff3f291f.toInt(),
        )

        val Espresso = JukeboxColors(
            text = 0xffe8d4b5.toInt(),
            secondary = 0xffd9c2a1.toInt(),
            keyText = 0xffe8d4b5.toInt(),
            panel = 0xff251912.toInt(),
            key = 0xff34241b.toInt(),
            shadow = 0xff130d09.toInt(),
            footer = 0xff1b120e.toInt(),
            keyDetail = 0xffbea185.toInt(),
            keyDisabled = 0xffa28a75.toInt(),
            keySelected = 0xff563a28.toInt(),
            keyPressed = 0x38e3ad64,
            progressActive = 0xffffefd7.toInt(),
            progressCompleted = 0xffbea185.toInt(),
            themeIcon = 0xffdab88b.toInt(),
            accent = 0xffe3ad64.toInt(),
        )
    }
}
