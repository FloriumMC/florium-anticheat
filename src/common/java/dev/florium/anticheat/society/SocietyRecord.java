package dev.florium.anticheat.society;

import java.util.UUID;

public class SocietyRecord {
    public SocietyRecord(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    public UUID uuid;
    public String name;
    public boolean nearby = false;
    public boolean attackBy = false;
    public boolean sneaking = false;
    public boolean killedBy = false;
    public boolean sharedItems = false;
}
