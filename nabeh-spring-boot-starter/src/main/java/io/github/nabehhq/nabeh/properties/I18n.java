package io.github.nabehhq.nabeh.properties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration properties under {@code nabeh.i18n.*}.
 */
public class I18n {

    private String defaultLocale = "en";
    private List<String> enabledLocales = new ArrayList<>();
    private String dataLanguage = "en";
    private List<String> locations = new ArrayList<>(List.of("classpath:nabeh/i18n/"));
    private Duration cacheTtl = Duration.ofHours(1);

    public String getDefaultLocale() {
        return defaultLocale;
    }

    public void setDefaultLocale(String defaultLocale) {
        this.defaultLocale = defaultLocale;
    }

    public List<String> getEnabledLocales() {
        return enabledLocales;
    }

    public void setEnabledLocales(List<String> enabledLocales) {
        this.enabledLocales = enabledLocales == null ? new ArrayList<>() : new ArrayList<>(enabledLocales);
    }

    public String getDataLanguage() {
        return dataLanguage;
    }

    public void setDataLanguage(String dataLanguage) {
        this.dataLanguage = dataLanguage;
    }

    public List<String> getLocations() {
        return locations;
    }

    public void setLocations(List<String> locations) {
        this.locations = locations == null ? new ArrayList<>() : new ArrayList<>(locations);
    }

    public Duration getCacheTtl() {
        return cacheTtl;
    }

    public void setCacheTtl(Duration cacheTtl) {
        this.cacheTtl = cacheTtl == null ? Duration.ZERO : cacheTtl;
    }
}
