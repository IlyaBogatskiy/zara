package com.ibdev.bot.zara.client;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * @author i.bogatskii
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class SizeInfo {

    private String size;
    private boolean sizeAvailability;

    /**
     * Zara marks the size {@code back_soon} or {@code coming_soon}: not buyable yet (so
     * sizeAvailability is false and monitoring treats it as out of stock), but expected; the picker
     * shows it as «скоро в продаже».
     */
    private boolean comingSoon;

    public SizeInfo(final String size, final boolean sizeAvailability) {
        this(size, sizeAvailability, false);
    }
}
