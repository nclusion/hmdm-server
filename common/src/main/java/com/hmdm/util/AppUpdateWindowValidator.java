/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.util;

import com.hmdm.persistence.domain.Configuration;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * <p>Normalizes and validates the optional second application update window on a {@link Configuration}.</p>
 */
public final class AppUpdateWindowValidator {

    public static final int MIN_GAP_MINUTES = 30;
    private static final int MINUTES_PER_DAY = 24 * 60;
    private static final Pattern TIME_PATTERN = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");

    public static final String ERROR_SCHEDULE_DISABLED = "error.app.update.window2.schedule.disabled";
    public static final String ERROR_INCOMPLETE = "error.app.update.window2.incomplete";
    public static final String ERROR_FORMAT = "error.app.update.window.format";
    public static final String ERROR_SAME_TIME = "error.app.update.window.same.time";
    public static final String ERROR_OVERLAP = "error.app.update.window.overlap";
    public static final String ERROR_GAP = "error.app.update.window.gap";

    private AppUpdateWindowValidator() {
    }

    /**
     * <p>Trims whitespace on second-window fields, converts blank strings to {@code null}, and clears second-window
     * fields whenever scheduled app updates are disabled.</p>
     *
     * @param configuration a configuration to normalize in place; ignored if {@code null}.
     */
    public static void normalize(Configuration configuration) {
        if (configuration == null) {
            return;
        }
        if (!configuration.isScheduleAppUpdate()) {
            configuration.setAppUpdateFrom2(null);
            configuration.setAppUpdateTo2(null);
            return;
        }
        configuration.setAppUpdateFrom2(trimToNull(configuration.getAppUpdateFrom2()));
        configuration.setAppUpdateTo2(trimToNull(configuration.getAppUpdateTo2()));
        if (configuration.getAppUpdateFrom2() != null || configuration.getAppUpdateTo2() != null) {
            configuration.setAppUpdateFrom(trimToNull(configuration.getAppUpdateFrom()));
            configuration.setAppUpdateTo(trimToNull(configuration.getAppUpdateTo()));
        }
    }

    /**
     * <p>Validates the optional second application update window relative to the first window.</p>
     *
     * <p>Single-window configurations (both {@code appUpdateFrom2} and {@code appUpdateTo2} null or blank) always pass
     * so legacy configurations remain unaffected.</p>
     *
     * @param configuration a configuration to validate.
     * @return an empty {@link Optional} if valid, or a localization key describing the validation failure.
     */
    public static Optional<String> validate(Configuration configuration) {
        if (configuration == null) {
            return Optional.empty();
        }

        String from2 = trimToNull(configuration.getAppUpdateFrom2());
        String to2 = trimToNull(configuration.getAppUpdateTo2());
        if (from2 == null && to2 == null) {
            return Optional.empty();
        }

        if (!configuration.isScheduleAppUpdate()) {
            return Optional.of(ERROR_SCHEDULE_DISABLED);
        }

        String from1 = trimToNull(configuration.getAppUpdateFrom());
        String to1 = trimToNull(configuration.getAppUpdateTo());
        if (from1 == null || to1 == null || from2 == null || to2 == null) {
            return Optional.of(ERROR_INCOMPLETE);
        }

        if (!isValidTime(from1) || !isValidTime(to1) || !isValidTime(from2) || !isValidTime(to2)) {
            return Optional.of(ERROR_FORMAT);
        }

        int s1 = parseMinutes(from1);
        int e1 = parseMinutes(to1);
        int s2 = parseMinutes(from2);
        int e2 = parseMinutes(to2);

        if (s1 < 0 || s1 >= MINUTES_PER_DAY || e1 < 0 || e1 >= MINUTES_PER_DAY
                || s2 < 0 || s2 >= MINUTES_PER_DAY || e2 < 0 || e2 >= MINUTES_PER_DAY) {
            return Optional.of(ERROR_FORMAT);
        }

        if (s1 == e1 || s2 == e2) {
            return Optional.of(ERROR_SAME_TIME);
        }

        int d1 = (e1 - s1 + MINUTES_PER_DAY) % MINUTES_PER_DAY;
        int d2 = (e2 - s2 + MINUTES_PER_DAY) % MINUTES_PER_DAY;
        int offset = (s2 - s1 + MINUTES_PER_DAY) % MINUTES_PER_DAY;
        int gap12 = offset - d1;
        int gap21 = MINUTES_PER_DAY - offset - d2;

        if (offset == 0 || gap12 <= 0 || gap21 <= 0) {
            return Optional.of(ERROR_OVERLAP);
        }

        if (gap12 < MIN_GAP_MINUTES || gap21 < MIN_GAP_MINUTES) {
            return Optional.of(ERROR_GAP);
        }

        return Optional.empty();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isValidTime(String value) {
        return TIME_PATTERN.matcher(value).matches();
    }

    private static int parseMinutes(String value) {
        int hours = Integer.parseInt(value.substring(0, 2));
        int minutes = Integer.parseInt(value.substring(3, 5));
        if (hours < 0 || hours > 23 || minutes < 0 || minutes > 59) {
            throw new IllegalArgumentException("Invalid HH:mm time: " + value);
        }
        return hours * 60 + minutes;
    }
}
