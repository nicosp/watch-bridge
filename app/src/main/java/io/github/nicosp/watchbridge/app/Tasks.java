package io.github.nicosp.watchbridge.app;

import java.util.List;
import java.util.Map;

/** The task app the watch's reminders are kept in (TasksOrg), in one list of their own. A method throws when the app doesn't answer. */
interface Tasks {
    /** One task. Times in ms; due and completedAt 0: none. */
    final class Row {
        long id, due, completedAt, modifiedAt; String title, notes, recurrence = ""; boolean allDay;
    }
    /** Every task in the list. */
    List<Row> all();
    /** The task, or null when it is gone. */
    Row get(long id);
    /** Makes a task in the list from these columns; its id, or -1. */
    long add(Map<String, Object> values);
    /** Changes these columns; false when the task is gone. */
    boolean update(long id, Map<String, Object> values);
    void delete(long id);
}
