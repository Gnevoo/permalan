package dev.permalan.mc;

/** What PermaLAN's mixin adds to the server. */
public interface MinecraftServerAccessor {
    LevelStorage getStorageSource();

    int permalan$tickCount();

    Thread permalan$thread();
}
