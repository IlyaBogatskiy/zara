package com.ibdev.bot.zara.projectmap;

import java.util.List;

/**
 * One bean of the exported application context. {@code type} is the user class (no CGLIB or Mockito
 * suffix), {@code scope} is {@code singleton} when the definition leaves it blank, and both edge lists
 * are sorted bean names.
 */
record BeanInfo(String name, String type, String scope, BeanOrigin origin, List<String> dependencies,
                List<String> dependents, boolean mocked) {

    /**
     * Package of {@code type}, or {@code ""} when the type is unknown or in the default package.
     */
    String typePackage() {
        int dot = type == null ? -1 : type.lastIndexOf('.');
        return dot < 0 ? "" : type.substring(0, dot);
    }
}
