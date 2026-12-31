package com.github.paul035;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

public class LocaleHelper {

    public static Context setLocale(Context context, String language) {
        if (language == null || language.isEmpty())
            return context;
        Configuration override = new Configuration();
        override.fontScale = 0;
        override.setLocale(toLocale(language));
        return context.createConfigurationContext(override);
    }

    private static Locale toLocale(String language) {
        String[] codes = language.split("-");
        String lang = codes[0];
        String country = codes.length > 1 ? codes[1] : "";
        if (country.startsWith("r") && country.length() > 1)
            country = country.substring(1);
        return country.isEmpty() ? new Locale(lang) : new Locale(lang, country);
    }
}
