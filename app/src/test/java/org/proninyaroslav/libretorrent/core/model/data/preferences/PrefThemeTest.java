/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.core.model.data.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PrefThemeTest {
    @Test
    public void legacyAndUnknownThemesResolveToDark() {
        assertTrue(PrefTheme.fromId(0) instanceof PrefTheme.Dark);
        assertTrue(PrefTheme.fromId(1) instanceof PrefTheme.Dark);
        assertTrue(PrefTheme.fromId(2) instanceof PrefTheme.Dark);
        assertTrue(PrefTheme.fromId(Integer.MIN_VALUE) instanceof PrefTheme.Dark);
        assertTrue(PrefTheme.fromId(Integer.MAX_VALUE) instanceof PrefTheme.Dark);
    }

    @Test
    public void settingsIndexIsClamped() {
        assertEquals(0, PrefTheme.clampIndex(-1, 2));
        assertEquals(0, PrefTheme.clampIndex(0, 2));
        assertEquals(1, PrefTheme.clampIndex(1, 2));
        assertEquals(1, PrefTheme.clampIndex(2, 2));
        assertEquals(1, PrefTheme.clampIndex(Integer.MAX_VALUE, 2));
        assertEquals(0, PrefTheme.clampIndex(1, 0));
    }
}
