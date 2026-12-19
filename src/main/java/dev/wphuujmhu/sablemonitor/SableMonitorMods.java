package dev.wphuujmhu.sablemonitor;

import net.neoforged.fml.loading.LoadingModList;

import java.util.Locale;

public enum SableMonitorMods {
    SIMULATED;

    private final String id;
    private final boolean isLoaded;

    SableMonitorMods() {
        this.id = name().toLowerCase(Locale.ROOT);
        this.isLoaded = LoadingModList.get().getModFileById(this.id) != null;
    }

    public String id() {
        return this.id;
    }

    public boolean isLoaded() {
        return this.isLoaded;
    }
}
