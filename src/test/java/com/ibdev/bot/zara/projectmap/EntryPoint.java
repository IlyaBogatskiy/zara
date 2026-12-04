package com.ibdev.bot.zara.projectmap;

/**
 * A non-HTTP trigger of project code: {@code kind} is {@code scheduled} (detail = the trigger
 * attributes) or {@code event} (detail = the event type names).
 */
record EntryPoint(String kind, String handler, String detail) {
}
