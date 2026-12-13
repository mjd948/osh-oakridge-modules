/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;
import java.util.Set;

/**
 * Vaadin-free 11-language resolver for OpenSensorHub {@code ConfigMessages*.properties}
 * metadata and per-module localized {@code i18n/README*.md} documentation.
 */
public final class ModuleI18nResolver {

    private static final ResourceBundle.Control NO_FALLBACK_CONTROL =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    public static final List<Locale> SUPPORTED_LOCALES = List.of(
            Locale.ENGLISH,
            Locale.forLanguageTag("es"),
            Locale.FRENCH,
            Locale.forLanguageTag("el"),
            Locale.forLanguageTag("zh"),
            Locale.forLanguageTag("hi"),
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("bn"),
            Locale.forLanguageTag("pt"),
            Locale.forLanguageTag("ru"),
            Locale.forLanguageTag("ur")
    );

    public static final List<String> SUPPORTED_LANG_CODES = List.of(
            "en", "es", "fr", "el", "zh", "hi", "ar", "bn", "pt", "ru", "ur"
    );

    private static final Map<String, String> LANGUAGE_ALIASES = Map.of(
            "cmn", "zh",
            "arb", "ar"
    );

    private static final Set<String> RTL_LANGUAGES = Set.of("ar", "ur");

    private ModuleI18nResolver() {
    }

    public static Locale normalizeLocale(String languageTag) {
        if (languageTag == null || languageTag.isBlank()) {
            return Locale.ENGLISH;
        }
        String cleaned = languageTag.trim().replace('_', '-');
        int comma = cleaned.indexOf(',');
        if (comma > 0) {
            cleaned = cleaned.substring(0, comma).trim();
        }
        int semi = cleaned.indexOf(';');
        if (semi > 0) {
            cleaned = cleaned.substring(0, semi).trim();
        }
        int dash = cleaned.indexOf('-');
        String primary = (dash > 0 ? cleaned.substring(0, dash) : cleaned).toLowerCase(Locale.ROOT);
        String canonical = LANGUAGE_ALIASES.getOrDefault(primary, primary);
        for (Locale loc : SUPPORTED_LOCALES) {
            if (loc.getLanguage().equals(canonical)) {
                return loc;
            }
        }
        return Locale.ENGLISH;
    }

    public static Locale normalizeLocale(Locale locale) {
        if (locale == null) {
            return Locale.ENGLISH;
        }
        return normalizeLocale(locale.getLanguage());
    }

    public static boolean isRtl(Locale locale) {
        return RTL_LANGUAGES.contains(normalizeLocale(locale).getLanguage());
    }

    public static String textDirection(Locale locale) {
        return isRtl(locale) ? "rtl" : "ltr";
    }

    /**
     * Translates configuration metadata stored beside {@code configClass} in
     * {@code <package>.i18n.ConfigMessages[_<lang>].properties}. Falls back to English
     * when the target locale lacks a key, then to {@code fallback}.
     */
    public static String trConfig(Locale locale, Class<?> configClass, String keySuffix, String fallback) {
        if (configClass == null || keySuffix == null || keySuffix.isBlank()) {
            return fallback;
        }
        Locale normalized = normalizeLocale(locale);
        String localized = lookupConfigKey(normalized, configClass, keySuffix);
        if (localized != null && !localized.isBlank()) {
            return localized;
        }
        if (!Locale.ENGLISH.equals(normalized)) {
            String english = lookupConfigKey(Locale.ENGLISH, configClass, keySuffix);
            if (english != null && !english.isBlank()) {
                return english;
            }
        }
        return fallback;
    }

    /**
     * Strict single-locale lookup without English fallback (used by parity tests).
     */
    public static String trConfigExact(Locale locale, Class<?> configClass, String keySuffix, String fallback) {
        if (configClass == null || keySuffix == null || keySuffix.isBlank()) {
            return fallback;
        }
        String value = lookupConfigKey(normalizeLocale(locale), configClass, keySuffix);
        return value != null ? value : fallback;
    }

    private static String lookupConfigKey(Locale locale, Class<?> configClass, String keySuffix) {
        Package pkg = configClass.getPackage();
        if (pkg == null) {
            return null;
        }
        String packageName = pkg.getName();
        String bundleName = packageName + ".i18n.ConfigMessages";
        String relativeClassName = configClass.getName()
                .substring(packageName.length() + 1)
                .replace('$', '.');
        String key = relativeClassName + "." + keySuffix;
        try {
            ClassLoader cl = configClass.getClassLoader();
            ResourceBundle bundle = cl != null
                    ? ResourceBundle.getBundle(bundleName, locale, cl, NO_FALLBACK_CONTROL)
                    : ResourceBundle.getBundle(bundleName, locale, NO_FALLBACK_CONTROL);
            return bundle.containsKey(key) ? bundle.getString(key) : null;
        } catch (MissingResourceException ignored) {
            return null;
        }
    }

    public record ModuleReadme(
            String markdown,
            String resolvedLang,
            String direction
    ) {}

    /**
     * Loads a localized {@code i18n/README_<lang>.md} (or {@code i18n/README.md})
     * resource packaged alongside {@code configClass} or its superclasses.
     */
    public static ModuleReadme loadReadme(Class<?> configClass, Locale requestedLocale) {
        if (configClass == null) {
            return null;
        }
        Locale normalized = normalizeLocale(requestedLocale);
        String lang = normalized.getLanguage();
        Class<?> cursor = configClass;
        while (cursor != null && cursor != Object.class) {
            if (!"en".equals(lang)) {
                String localized = readResourceText(cursor, "i18n/README_" + lang + ".md");
                if (localized != null && !localized.isBlank()) {
                    return new ModuleReadme(localized, lang, textDirection(normalized));
                }
            }
            String english = readResourceText(cursor, "i18n/README.md");
            if (english != null && !english.isBlank()) {
                return new ModuleReadme(english, "en", "ltr");
            }
            cursor = cursor.getSuperclass();
        }
        return null;
    }

    public static boolean hasReadme(Class<?> configClass) {
        return loadReadme(configClass, Locale.ENGLISH) != null;
    }

    private static String readResourceText(Class<?> anchor, String relativePath) {
        try (InputStream in = anchor.getResourceAsStream(relativePath)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            return null;
        }
    }
}
