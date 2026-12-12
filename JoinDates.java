package ru.otherworld.link;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.UUID;

/** Даты первого входа, хранятся в мире (data/otherworldlink_joins.dat). */
public class JoinDates extends SavedData {
    private final CompoundTag dates;

    private JoinDates(CompoundTag dates) {
        this.dates = dates;
    }

    public static JoinDates get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                tag -> new JoinDates(tag.getCompound("dates")),
                () -> new JoinDates(new CompoundTag()),
                "otherworldlink_joins");
    }

    /** Unix-время в секундах. Запоминается при первом обращении. */
    public long firstJoin(UUID uuid) {
        String key = uuid.toString();
        if (!dates.contains(key)) {
            dates.putLong(key, System.currentTimeMillis() / 1000);
            setDirty();
        }
        return dates.getLong(key);
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.put("dates", dates);
        return tag;
    }
}
