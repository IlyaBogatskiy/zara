package com.ibdev.bot.zara.projectmap;

/**
 * One HTTP mapping of a project controller: {@code httpMethod} is {@code ANY} when the mapping does not
 * constrain it, {@code handler} is {@code SimpleClassName#method}.
 */
record EndpointInfo(String httpMethod, String path, String handler) {
}
