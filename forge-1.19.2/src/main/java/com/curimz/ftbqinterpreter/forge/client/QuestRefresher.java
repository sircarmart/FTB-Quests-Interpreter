package com.curimz.ftbqinterpreter.forge.client;

import com.curimz.ftbqinterpreter.forge.FtbqInterpreter;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.TextBox;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.util.ClientUtils;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.gui.quests.QuestScreen;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Makes FTB Quests re-read quest text after translations arrive (or the locale / "show original" state changes).
 *
 * <p>Approach: {@code ClientQuestFile.clearCachedData()} (drops the cached title/subtitle/description Components)
 * followed by {@code questScreen.refreshWidgets()} on the open quest book. This is the same widget rebuild FTB Quests
 * itself does when a quest completes; it keeps the chapter, scroll position, zoom, open quest and description page.
 * {@code ClientQuestFile.refreshGui()} was not used: it closes and reopens the screen, which loses the open quest
 * and resets hover state.
 *
 * <p>Requests are coalesced: at most one refresh per {@value #MIN_INTERVAL_MS} ms, run from the client tick.
 * Never refreshes in edit mode, and postpones while a text box in the quest screen has focus.
 */
public final class QuestRefresher {

    static final long MIN_INTERVAL_MS = 750;

    /** Wall-clock time a refresh is due at, 0 if none is requested. */
    private final AtomicLong dueAt = new AtomicLong();
    private long lastRefresh;
    /** Caches were cleared while the quest book was not the current screen; rebuild when it is again. */
    private boolean widgetsStale;

    /** Throttled refresh; safe from any thread. */
    public void requestRefresh() {
        long earliest = System.currentTimeMillis() + MIN_INTERVAL_MS;
        dueAt.accumulateAndGet(earliest, (cur, req) -> cur == 0 ? req : Math.min(cur, req));
    }

    /** Refresh on the next client tick (e.g. "show original" key toggled). */
    public void requestImmediateRefresh() {
        dueAt.set(1);
    }

    /** True when no refresh is requested or waiting for the quest book to be shown again. */
    public boolean isIdle() {
        return dueAt.get() == 0 && !widgetsStale;
    }

    /** Called every client tick on the client thread. */
    public void tick() {
        long due = dueAt.get();
        long now = System.currentTimeMillis();
        if (due != 0 && now >= due) {
            if (due != 1 && now - lastRefresh < MIN_INTERVAL_MS) {
                return;
            }
            if (refreshNow()) {
                dueAt.compareAndSet(due, 0);
                lastRefresh = now;
            } else {
                dueAt.compareAndSet(due, now + MIN_INTERVAL_MS); // retry later
            }
        } else if (widgetsStale) {
            QuestScreen screen = ClientUtils.getCurrentGuiAs(QuestScreen.class);
            if (screen != null && !hasFocusedTextBox(screen)) {
                widgetsStale = false;
                refreshWidgets(screen);
            }
        }
    }

    /** @return false if the refresh must be retried later */
    private boolean refreshNow() {
        try {
            if (!ClientQuestFile.exists()) {
                return true; // nothing loaded; text is parsed fresh when quests arrive
            }
            ClientQuestFile file = ClientQuestFile.INSTANCE;
            if (file.canEdit()) {
                return true; // edit mode shows original text; FTB refreshes itself when edit mode toggles
            }
            QuestScreen screen = ClientUtils.getCurrentGuiAs(QuestScreen.class);
            if (screen != null && hasFocusedTextBox(screen)) {
                return false;
            }
            file.clearCachedData();
            if (screen != null) {
                refreshWidgets(screen);
            } else if (file.questScreen != null) {
                widgetsStale = true;
            }
            return true;
        } catch (Throwable t) {
            FtbqInterpreter.LOGGER.debug("Quest screen refresh failed", t);
            return true;
        }
    }

    private void refreshWidgets(QuestScreen screen) {
        try {
            screen.refreshWidgets();
        } catch (Throwable t) {
            FtbqInterpreter.LOGGER.debug("Quest screen widget rebuild failed", t);
        }
    }

    private static boolean hasFocusedTextBox(Panel panel) {
        for (Widget w : panel.widgets) {
            if (w instanceof TextBox box && box.isFocused()) {
                return true;
            }
            if (w instanceof Panel p && hasFocusedTextBox(p)) {
                return true;
            }
        }
        return false;
    }
}
