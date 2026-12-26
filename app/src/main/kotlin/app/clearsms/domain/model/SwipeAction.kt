package app.clearsms.domain.model

/** What a horizontal swipe on an inbox row does. */
enum class SwipeAction {
    NONE,
    TOGGLE_READ,
    DELETE,
    ARCHIVE,
    ;

    /**
     * What this swipe actually does when archiving is [archivingEnabled]
     * (Settings -> Messages -> Archived messages): with archiving off an
     * Archive swipe does nothing. The stored choice is kept, so turning
     * archiving back on restores it.
     */
    fun effective(archivingEnabled: Boolean): SwipeAction = if (this == ARCHIVE && !archivingEnabled) NONE else this

    companion object {
        /** The swipe actions Settings offers: Archive only while archiving is on. */
        fun choices(archivingEnabled: Boolean): List<SwipeAction> = entries.filter { it.effective(archivingEnabled) == it }
    }
}
