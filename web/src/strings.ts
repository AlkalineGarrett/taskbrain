/**
 * User-facing text strings.
 *
 * A string shared with Android is declared with `android(key, text)`: `key` names its entry in
 * app/src/main/res/values/strings.xml, and strings.test.ts fails if the two texts differ or the
 * key doesn't exist. Plain literals are web-only.
 */
function android<T extends string>(_key: string, text: T): T {
  return text
}

// App
export const APP_NAME = android('app_name', 'TaskBrain')

// Navigation
export const NAV_CURRENT_NOTE = android('title_current_note', 'Current note')
export const NAV_ALL_NOTES = android('title_note_list', 'All notes')
export const NAV_ALARMS = android('title_notifications', 'Alarms')
export const NAV_ADMIN = android('title_admin', 'Admin')
export const NAV_SCHEDULES = android('title_schedules', 'Schedules')

// Auth
export const SIGN_IN_WITH_GOOGLE = android('sign_in_google', 'Sign in with Google')
export const SIGNING_IN = 'Signing in...'
export const SIGN_OUT = android('action_sign_out', 'Sign out')
export const LOGIN_SUBTITLE = 'Task management'

// Common actions
export const OK = android('action_ok', 'OK')
export const CANCEL = android('action_cancel', 'Cancel')
export const CLOSE = android('action_close', 'Close')
export const DISMISS = android('action_dismiss', 'Dismiss')
export const DELETE = android('action_delete', 'Delete')
export const UPDATE = android('action_update', 'Update')
export const NEXT = android('action_next', 'Next')
export const CLEAR = android('action_clear', 'Clear')
export const CONFIRM = android('action_confirm', 'Confirm')
export const COPY = android('action_copy', 'Copy')
export const CUT = android('action_cut', 'Cut')
export const SELECT_ALL = android('action_select_all', 'Select All')
export const SELECT_CHILDREN = android('action_select_children', 'Select children')
export const UNSELECT = android('action_unselect', 'Unselect')
export const PASTE = android('action_paste', 'Paste')
export const SEND = android('action_send', 'Send')
export const COLLAPSE = android('action_collapse', 'Collapse')
export const REFRESH = android('action_refresh', 'Refresh')
// Firestore usage diagnostic
export const FIRESTORE_USAGE = android('action_firestore_usage', 'Usage')
export const FIRESTORE_USAGE_TITLE = android('firestore_usage_title', 'Firestore Usage')
export const FIRESTORE_USAGE_CLOSE = android('action_close', 'Close')
export const FIRESTORE_USAGE_RESET = android('firestore_usage_reset', 'Reset counters')

// NoteBranch list
export const ADD_NOTE = android('action_add_note', 'New note')

// NoteBranch list sort modes
export const SORT_RECENT = android('sort_recent', 'Recent')
export const SORT_FREQUENT = android('sort_frequent', 'Frequent')
export const SORT_CONSISTENT = android('sort_consistent', 'Consistent')
export const SORT_ALPHABETICAL = android('sort_alphabetical', 'A–Z')
export const DELETE_NOTE = android('action_delete_note', 'Delete note')
export const RESTORE_NOTE = android('action_restore_note', 'Restore note')
export const COPY_REFERENCE = android('action_copy_reference', 'Copy reference')
export const COPY_LINE_REFERENCE = android('command_copy_line_reference', 'Copy line reference')
export const COMMAND_MARK_CANCELLED = android('command_mark_cancelled', 'Mark task(s) cancelled')
export const MORE_ACTIONS = android('command_more_actions', 'More actions')
export const SHOW_DELETED = 'Show deleted'
export const SECTION_DELETED_NOTES = android('section_deleted_notes', 'Deleted notes')
export const NO_NOTES_FOUND = android('no_notes_found', 'No notes found')
export const NO_DELETED_NOTES = 'No deleted notes'
export const EMPTY_NOTE = android('empty_note', 'Empty Note')

// Status
export const SAVE = android('action_save', 'Save')
export const CREATE = android('action_create', 'Create')
export const SAVING = android('status_saving', 'Saving\u2026')
export const SAVED = android('status_saved', 'Saved')
export const UNSAVED = android('status_unsaved', 'Unsaved')
export const NEEDS_FIX = android('status_needs_fix', 'Fix')
export const TAB_NEEDS_FIX_INDICATOR = android('tab_needs_fix_indicator', 'Note was auto-healed — save to persist the fix')
export const LOADING = android('action_loading', 'Loading\u2026')
export const LOADING_NOTE = android('loading_note', 'Loading note\u2026')
export const REFRESHING = 'Refreshing\u2026'

// Error strings
export const ERROR_TITLE = android('error_title', 'Error')
export const ERROR_UNKNOWN = android('error_unknown', 'Unknown error')
export const ERROR_AN_ERROR_OCCURRED = android('error_an_error_occurred', 'An error occurred')
export const ERROR_LOAD = android('error_load', 'Load Error')
export const ERROR_SAVE = android('error_save', 'Save Error')
export const ERROR_CREATE_NOTE = android('error_create_note', 'Create Note Error')
export const ERROR_TABS = android('error_tabs', 'Tabs Error')
export const ERROR_ALARM = android('error_alarm', 'Alarm Error')

// NoteBranch actions
export const DELETE_NOTE_CONFIRM_TITLE = android('action_delete_note_confirm_title', 'Delete note?')
export const DELETE_NOTE_CONFIRM_MESSAGE = android('action_delete_note_confirm_message', 'This note will be moved to the deleted notes section.')
export const CLEAR_DELETED = 'Clear deleted'
export const CLEAR_DELETED_CONFIRM_TITLE = 'Permanently delete all?'
export const CLEAR_DELETED_CONFIRM_MESSAGE =
  'Every note in the deleted section will be removed from Firestore. This cannot be undone.'
export const clearedDeletedCount = (count: number) => `Cleared ${count} deleted note(s)`
export const NOTE_MENU = 'Note menu'

// NoteBranch editor
export const NEW_NOTE = android('new_note', 'New Note')
export const CLOSE_TAB = android('close_tab', 'Close tab')
export const TAB_MENU = android('tab_menu', 'Tab menu')
export const EMPTY_LINE = android('empty_line', '(empty line)')

// Command bar
export const COMMAND_TOGGLE_BULLET = android('command_toggle_bullet', 'Toggle bullet')
export const COMMAND_TOGGLE_CHECKBOX = android('command_toggle_checkbox', 'Toggle checkbox')
export const COMMAND_INDENT = android('command_indent', 'Indent')
export const COMMAND_UNINDENT = android('command_unindent', 'Unindent')
export const COMMAND_MOVE_UP = android('command_move_up', 'Move lines up')
export const COMMAND_MOVE_DOWN = android('command_move_down', 'Move lines down')
export const COMMAND_RECYCLE = android('command_recycle', 'Recycle: defer past same-state siblings')
export const COMMAND_ADD_ALARM = android('command_add_alarm', 'Add alarm')

// Completed summary
export const COMPLETED_COUNT = android('completed_count', '(%d completed)')
export const MORE_COUNT = android('hopper_more_count', '(%d more)')

// Inline editor
export const EDITING_NOTE = 'Editing note'
export const MODIFIED = 'Modified'
export const SAVE_AND_CLOSE = 'Save & Close'
export const DISCARD_UNSAVED = 'Discard unsaved changes?'

// Alarm config dialog
export const ALARM_SHOW_UPCOMING = android('alarm_show_upcoming', 'Show in Upcoming list')
export const ALARM_LOCK_SCREEN = android('alarm_lock_screen', 'Notification')
export const ALARM_URGENT = android('alarm_urgent', 'Lock screen')
export const ALARM_SOUND = android('alarm_sound', 'Sound alarm')
export const ALARM_DUE = android('alarm_due', 'Due')
export const ALARM_MINUTES_BEFORE = android('alarm_minutes_before', '%d min before')
export const ALARM_HOURS_BEFORE = android('alarm_hours_before', '%d hr before')
export const ALARM_AT_DUE_TIME = android('alarm_at_due_time', 'At due time')
export const ALARM_DONE = android('alarm_done', 'Done')
export const ALARM_CANCEL = android('alarm_cancel', 'Cancel Alarm')

// Alarm activity
export const ALARM_TYPE_ALARM = android('alarm_type_alarm', 'Alarm')
export const ALARM_TYPE_URGENT = android('alarm_type_urgent', 'Urgent')
export const ALARM_TYPE_REMINDER = android('alarm_type_reminder', 'Reminder')
export const ALARM_SNOOZE_FOR = android('alarm_snooze_for', 'Snooze for:')
export const ALARM_SNOOZE_2_MIN = android('alarm_snooze_2_min', '2 min')
export const ALARM_SNOOZE_10_MIN = android('alarm_snooze_10_min', '10 min')
export const ALARM_SNOOZE_1_HOUR = android('alarm_snooze_1_hour', '1 hour')
export const ALARM_MARK_DONE = android('alarm_mark_done', 'Mark Done')
export const ALARM_SKIP = 'Skip' // Android: alarm_skip — button label for skipping an alarm
export const ALARM_SNOOZE_NOTIFICATION = 'Snooze' // Android: alarm_snooze_notification
export const ALARM_DUE_FMT = 'Due %s' // Android: alarm_due_fmt

// Alarms screen
export const NO_ALARMS = android('no_alarms', 'No alarms')
export const SECTION_PAST_DUE = android('section_past_due', 'Past Due')
export const SECTION_UPCOMING = android('section_upcoming', 'Upcoming')
export const SECTION_LATER = android('section_later', 'Later')
export const SECTION_COMPLETED = android('section_completed', 'Completed')
export const SECTION_CANCELLED = android('section_cancelled', 'Skipped')
export const ALARM_MARK_DONE_DESC = android('alarm_mark_done_desc', 'Mark done')
export const ALARM_CANCEL_DESC = android('action_cancel', 'Cancel')
export const ALARM_REACTIVATE = android('alarm_reactivate', 'Reactivate')
export const ALARM_SKIPPED = android('section_cancelled', 'Skipped')
export const ALARM_REOPEN = android('alarm_reopen', 'Re-open')
export const ALARM_UNTITLED = android('alarm_untitled', 'Untitled alarm')
export const ALARM_DELETE_ALL = 'Delete all alarms'
export const ALARM_DELETE_ALL_CONFIRM = 'This will permanently delete all alarms and recurring alarm templates. This cannot be undone.'

// Permission warnings
export const PERMISSION_ISSUES = android('permission_issues', 'Permission Issues')
export const DIALOG_EXACT_ALARMS_TITLE = android('dialog_exact_alarms_title', 'Exact Alarms Disabled')
export const DIALOG_NOTIFICATIONS_TITLE = android('dialog_notifications_title', 'Notifications Disabled')
export const DIALOG_SCHEDULING_TITLE = android('dialog_scheduling_title', 'Alarm Scheduling Issue')
export const DIALOG_SCHEDULING_MESSAGE = android('dialog_scheduling_message', 'The alarm was saved but may not trigger at the expected time.')

// Redo error
export const REDO_FAILED = android('redo_failed', 'Redo Failed')
export const REDO_ERROR = android('redo_error', 'Redo Error')

// Recurrence config
export const RECURRENCE_REPEAT = android('recurrence_repeat', 'Repeat')
export const RECURRENCE_FIXED_SCHEDULE = android('recurrence_fixed_schedule', 'Fixed schedule')
export const RECURRENCE_AFTER_COMPLETION = android('recurrence_after_completion', 'After completion')
export const RECURRENCE_FREQUENCY = android('recurrence_frequency', 'Frequency')
export const RECURRENCE_CUSTOM = android('recurrence_custom', 'Custom')
export const RECURRENCE_CUSTOM_INTERVAL = android('recurrence_custom_interval', 'Custom interval')
export const RECURRENCE_EVERY = android('recurrence_every', 'Every')
export const RECURRENCE_ON_DAYS = android('recurrence_on_days', 'On days')
export const RECURRENCE_INTERVAL_AFTER_COMPLETION = android('recurrence_interval_after_completion', 'Repeat interval after completion')
export const RECURRENCE_ENDS = android('recurrence_ends', 'Ends')
export const RECURRENCE_AFTER = android('recurrence_after', 'After')
export const RECURRENCE_TIMES = android('recurrence_times', 'times')
export const RECURRENCE_EDIT = android('recurrence_edit', 'Edit recurrence')

// Alarm mode toggle
export const ALARM_MODE_INSTANCE = android('alarm_mode_instance', 'This instance')
export const ALARM_MODE_RECURRENCE = android('alarm_mode_recurrence', 'Recurrence')
export const ALARM_ALSO_UPDATE_NEXT = android('alarm_also_update_next', 'Also update next instance')
export const ALARM_ALSO_UPDATE_RECURRENCE = android('alarm_also_update_recurrence', 'Also update recurrence')

// Recurrence descriptions
export const RECURRENCE_DESC_DAILY = android('recurrence_desc_daily', 'Repeats daily')
export const RECURRENCE_DESC_WEEKDAYS = android('recurrence_desc_weekdays', 'Repeats on weekdays')
export const RECURRENCE_DESC_WEEKLY = android('recurrence_desc_weekly', 'Repeats weekly')
export const RECURRENCE_DESC_MONTHLY = android('recurrence_desc_monthly', 'Repeats monthly')
export const RECURRENCE_DESC_UNKNOWN = android('recurrence_desc_unknown', 'Repeating alarm')

// Date/time picker
export const DATETIME_NOT_SET = android('datetime_not_set', 'Not set')
export const DATETIME_DATE = android('datetime_date', 'Date')
export const DATETIME_TIME = android('datetime_time', 'Time')
export const DATETIME_SELECT_TIME = android('datetime_select_time', 'Select time')

// Schedules screen
export const SCHEDULE_UNKNOWN_NOTE = android('schedule_unknown_note', 'Unknown note')
export const SCHEDULE_UNKNOWN = android('schedule_unknown', 'Unknown')
export const SCHEDULE_MANUAL_RUN = android('schedule_manual_run', 'Manual run')
export const SCHEDULE_SUCCESS = android('schedule_success', 'Success')
export const SCHEDULE_FAILED = android('schedule_failed', 'Failed')

// Directive
export const DIRECTIVE_PLACEHOLDER = 'Directive source...'
export const EMPTY_VIEW = '[empty view]'

// Save error banner (web-only; Android surfaces save warnings via a dialog)
export const SAVE_ERROR_BANNER = 'Your changes may not have been saved'
export const SAVE_ERROR_DISMISS = android('action_dismiss', 'Dismiss')

// Sync error
export const SYNC_ERROR_BANNER = android('warning_sync_error', 'Note sync interrupted — changes from other devices may not appear')

// Search
export const SEARCH = android('action_search', 'Search')
export const SEARCH_HINT = 'Search notes\u2026'
export const SEARCH_FILTER_NAME = android('search_filter_name', 'Name')
export const SEARCH_FILTER_CONTENT = android('search_filter_content', 'Content')
export const SEARCH_GO = android('search_go', 'Go')
export const SEARCH_NO_RESULTS = android('search_no_results', 'No matching notes')
export const SEARCH_HISTORY = android('search_history', 'Recent searches')
export const SEARCH_HISTORY_BUTTON = android('search_history_button', 'Search history')

// Offline indicators
export const OFFLINE_BANNER_MESSAGE = android('offline_banner_message', 'You\u2019re offline \u2014 changes will sync when reconnected')
export const SYNCED_BANNER_MESSAGE = android('synced_banner_message', 'Changes synced')
export const AI_UNAVAILABLE_OFFLINE = android('ai_unavailable_offline', 'AI unavailable offline')

// Tabs
export const EMPTY_TAB = '(empty)'

export const GLYPH_LABELS = ['Unchecked', 'Checked', 'Implied checked', 'Canceled', 'Bullet', 'Plain text'] as const

export const HIDDEN_COUNT = android('scheduled_hidden_count', '(%d hidden)')

// Visibility bands (show_future, show_hidden, future_count).
export const FUTURE_COUNT = "(%d future)"


export const COMPLETED_BAND_COUNT = "(%d completed)"
