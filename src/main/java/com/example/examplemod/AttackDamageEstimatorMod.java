package com.example.examplemod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.Vec3;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;
import net.minecraftforge.client.event.ClientChatReceivedEvent;

import java.util.*;
import java.util.stream.Collectors;

@Mod(modid = "MegaWalls DamageDealt", name = "MegaWalls DamageDealt", version = "1.0", clientSideOnly = true)
public class AttackDamageEstimatorMod {

    private static final int SWING_WINDOW_TICKS = 6;
    private static final double MAX_REACH = 4.5;
    private static final double MAX_REACH_PLAYER = 5.5;
    private static final double HIT_REACH_BONUS = 0.35;
    private static final double MAX_ANGLE_DEG = 90.0;
    private static final double BEST_SCORE_THRESHOLD = 17.0;
    private static final int GRACE_PERIOD_TICKS = 20;

    private static final int OVERLAY_X = 4;
    private static final int OVERLAY_Y = 10;
    private static final int LINE_HEIGHT = 10;

    private static final int RESET_HOLD_TICKS = 20;

    private int resetKeyHoldTicks = 0;
    private boolean resetTriggered = false;

    private final Minecraft mc = Minecraft.getMinecraft();

    private final Map<UUID, LinkedList<SwingInfo>> swingMap = new HashMap<>();
    private final Map<UUID, Float> prevHealth = new HashMap<>();
    private final Map<UUID, AttackStats> stats = new HashMap<>();
    private final Map<UUID, Integer> offlineTicker = new HashMap<>();
    private final Map<String, String> colorNameMap = new HashMap<>();

    private KeyBinding toggleOverlayKey;
    private KeyBinding resetKey;

    private enum OverlayMode { OFF, ALL, TEAM_ONLY }
    private OverlayMode overlayMode = OverlayMode.TEAM_ONLY;

    public AttackDamageEstimatorMod() {
        colorNameMap.put("§c", "Red");
        colorNameMap.put("§9", "Blue");
        colorNameMap.put("§e", "Yellow");
        colorNameMap.put("§a", "Green");
        colorNameMap.put("§d", "Pink");
        colorNameMap.put("§b", "Aqua");
        colorNameMap.put("§f", "White");
        colorNameMap.put("§6", "Orange");
        colorNameMap.put("§8", "Dark Gray");
        colorNameMap.put("§7", "Gray");
        colorNameMap.put("§2", "Dark Green");
        colorNameMap.put("§4", "Dark Red");
        colorNameMap.put("§5", "Purple");
        colorNameMap.put("§0", "Black");
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(this);
        toggleOverlayKey = new KeyBinding("Toggle ADE Overlay Mode", Keyboard.KEY_O, "attackdamageest");
        resetKey = new KeyBinding("Reset ADE Stats", Keyboard.KEY_I, "attackdamageest");
        ClientRegistry.registerKeyBinding(toggleOverlayKey);
        ClientRegistry.registerKeyBinding(resetKey);
    }

    @SubscribeEvent
    public void onChat(ClientChatReceivedEvent event) {
        if (event.message == null) return;

        String msg = event.message.getUnformattedText();

        if (msg.contains("All withers are dead! 1 second until deathmatch!")) {
            stats.clear();
            swingMap.clear();
            prevHealth.clear();
            offlineTicker.clear();
            sendChat("§cAuto reset (Deathmatch)");
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent ev) {
        if (ev.phase != TickEvent.Phase.END) return;
        if (mc.theWorld == null) return;

        handleInput();

        if (overlayMode == OverlayMode.OFF) {
            return;
        }

        int tick = (int) (mc.theWorld.getTotalWorldTime() & Integer.MAX_VALUE);

        ensureStatsForCurrentPlayers();
        updatePlayerInfos();
        manageOfflinePlayers();

        for (EntityPlayer p : mc.theWorld.playerEntities) {
            detectAndRecordSwing(p, tick);
        }

        for (Entity e : mc.theWorld.loadedEntityList) {
            if (!(e instanceof EntityLivingBase)) continue;
            EntityLivingBase living = (EntityLivingBase) e;
            UUID id = living.getUniqueID();
            float curHealth = living.getHealth();
            float prev = prevHealth.getOrDefault(id, curHealth);

            if (curHealth < prev - 0.001f) {
                float delta = prev - curHealth;
                handleHealthDecrease(living, delta, tick);
            }
            prevHealth.put(id, curHealth);
        }

        cleanupOldSwingInfos(tick);
    }

    private void handleInput() {
        if (toggleOverlayKey.isPressed()) {
            switch (overlayMode) {
                case TEAM_ONLY:
                    overlayMode = OverlayMode.ALL;
                    sendChat("Overlay ALL");
                    break;
                case ALL:
                    overlayMode = OverlayMode.OFF;
                    sendChat("Overlay OFF");
                    break;
                case OFF:
                default:
                    overlayMode = OverlayMode.TEAM_ONLY;
                    sendChat("Overlay TEAM");
                    break;
            }
        }

        if (resetKey.isKeyDown()) {
            resetKeyHoldTicks++;
            if (!resetTriggered && resetKeyHoldTicks >= RESET_HOLD_TICKS) {
                stats.clear();
                offlineTicker.clear();
                swingMap.clear();
                prevHealth.clear();
                sendChat("§eStats reset (hold)");
                resetTriggered = true;
            }
        } else {
            resetKeyHoldTicks = 0;
            resetTriggered = false;
        }
    }

    private void sendChat(String msg) {
        if (mc != null && mc.thePlayer != null) {
            mc.thePlayer.addChatMessage(new ChatComponentText("§e[MWDMG] §r" + msg));
        }
    }

    private void ensureStatsForCurrentPlayers() {
        if (mc.theWorld == null) return;
        for (EntityPlayer p : mc.theWorld.playerEntities) {
            UUID id = p.getUniqueID();
            AttackStats s = stats.get(id);
            if (s == null) {
                s = new AttackStats();
                stats.put(id, s);
            }
            String nameToSet = p.getName();
            try {
                if (mc.getNetHandler() != null) {
                    NetworkPlayerInfo info = mc.getNetHandler().getPlayerInfo(id);
                    if (info != null) {
                        if (info.getDisplayName() != null) {
                            nameToSet = info.getDisplayName().getFormattedText();
                        } else {
                            nameToSet = ScorePlayerTeam.formatPlayerName(
                                    info.getPlayerTeam(),
                                    info.getGameProfile().getName()
                            );
                        }
                    }
                }
            } catch (Exception ignored) {}
            s.cachedName = nameToSet;

            if (mc.thePlayer != null && id.equals(mc.thePlayer.getUniqueID())) {
                offlineTicker.remove(id);
            }
        }
    }

    private void updatePlayerInfos() {
        if (mc.getNetHandler() == null) return;

        for (Map.Entry<UUID, AttackStats> entry : stats.entrySet()) {
            UUID id = entry.getKey();
            AttackStats stat = entry.getValue();

            try {
                NetworkPlayerInfo info = mc.getNetHandler().getPlayerInfo(id);
                if (info == null) continue;

                offlineTicker.remove(id);

                String displayName;
                try {
                    if (info.getDisplayName() != null) {
                        displayName = info.getDisplayName().getFormattedText();
                    } else {
                        displayName = ScorePlayerTeam.formatPlayerName(
                                info.getPlayerTeam(),
                                info.getGameProfile().getName()
                        );
                    }
                } catch (Exception ex) {
                    displayName = info.getGameProfile().getName();
                }
                stat.cachedName = displayName;

                ScorePlayerTeam team = info.getPlayerTeam();
                String prefix = null;

                if (team != null) {
                    try {
                        String p = team.getColorPrefix();
                        if (p != null && !p.trim().isEmpty() && p.length() >= 2 && p.charAt(0) == '§') {
                            prefix = p.substring(0, 2);
                        }
                    } catch (Exception ignored) {}
                }

                if (prefix == null) {
                    prefix = extractPrefixFromDisplayName(stat.cachedName);
                }

                stat.teamPrefix = (prefix != null) ? prefix : "N/A";
                stat.teamName = colorNameMap.containsKey(stat.teamPrefix)
                        ? colorNameMap.get(stat.teamPrefix)
                        : "No Team";
            } catch (Exception ignored) {}
        }
    }

    private String extractPrefixFromDisplayName(String formatted) {
        if (formatted == null) return null;
        int idx = formatted.indexOf('§');
        if (idx >= 0 && idx + 1 < formatted.length()) {
            return formatted.substring(idx, idx + 2);
        }
        return null;
    }

    private void manageOfflinePlayers() {
        if (mc.getNetHandler() == null) return;

        Set<UUID> tabUUIDs = new HashSet<>();
        try {
            for (NetworkPlayerInfo info : mc.getNetHandler().getPlayerInfoMap()) {
                tabUUIDs.add(info.getGameProfile().getId());
            }
        } catch (Exception ignored) {}

        Iterator<Map.Entry<UUID, AttackStats>> it = stats.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, AttackStats> entry = it.next();
            UUID id = entry.getKey();

            if (mc.thePlayer != null && id.equals(mc.thePlayer.getUniqueID())) {
                offlineTicker.remove(id);
                continue;
            }

            if (!tabUUIDs.contains(id)) {
                int ticksGone = offlineTicker.getOrDefault(id, 0) + 1;
                offlineTicker.put(id, ticksGone);
                if (ticksGone > GRACE_PERIOD_TICKS) {
                    it.remove();
                    offlineTicker.remove(id);
                }
            } else {
                offlineTicker.remove(id);
            }
        }
    }

    private void detectAndRecordSwing(EntityPlayer p, int tick) {
        try {
            if (p.isSwingInProgress && p.swingProgressInt == 0) {
                UUID id = p.getUniqueID();
                LinkedList<SwingInfo> list = swingMap.computeIfAbsent(id, k -> new LinkedList<>());

                if (!list.isEmpty() && (tick - list.getFirst().tick) < 2) return;

                SwingInfo si = new SwingInfo(
                        tick,
                        p.rotationYaw,
                        p.rotationPitch,
                        p.getPositionEyes(1.0f)
                );
                list.addFirst(si);
                if (list.size() > 10) list.removeLast();
            }
        } catch (Exception ignored) {}
    }

    private void handleHealthDecrease(EntityLivingBase target, float delta, int tick) {
        List<Candidate> candidates = new ArrayList<>();

        String targetTeamPrefix = "N/A";
        if (target instanceof EntityPlayer) {
            try {
                NetworkPlayerInfo info = mc.getNetHandler().getPlayerInfo(target.getUniqueID());
                if (info != null && info.getPlayerTeam() != null) {
                    String p = info.getPlayerTeam().getColorPrefix();
                    if (p != null && p.length() >= 2 && p.charAt(0) == '§') {
                        targetTeamPrefix = p.substring(0, 2);
                    }
                }
            } catch (Exception ignored) {}
        }

        for (EntityPlayer p : mc.theWorld.playerEntities) {
            if (p.getUniqueID().equals(target.getUniqueID())) continue;

            String attackerTeamPrefix = "N/A";
            try {
                NetworkPlayerInfo info = mc.getNetHandler().getPlayerInfo(p.getUniqueID());
                if (info != null && info.getPlayerTeam() != null) {
                    String pre = info.getPlayerTeam().getColorPrefix();
                    if (pre != null && pre.length() >= 2 && pre.charAt(0) == '§') {
                        attackerTeamPrefix = pre.substring(0, 2);
                    }
                }
            } catch (Exception ignored) {}

            if (!targetTeamPrefix.equals("N/A")
                    && !attackerTeamPrefix.equals("N/A")
                    && targetTeamPrefix.equals(attackerTeamPrefix)) {
                continue;
            }

            LinkedList<SwingInfo> swings = swingMap.get(p.getUniqueID());
            if (swings == null) continue;

            for (SwingInfo si : swings) {
                int dt = tick - si.tick;
                if (dt < 0 || dt > SWING_WINDOW_TICKS) continue;

                double reach = distancePointToAABB(si.eyePos, target.getEntityBoundingBox());
                double adjustedReach = Math.max(0.0, reach - HIT_REACH_BONUS);
                double maxReach = (target instanceof EntityPlayer) ? MAX_REACH_PLAYER : MAX_REACH;
                if (adjustedReach > maxReach) continue;

                float[] need = getNeededRotations(si.eyePos, target);
                double angleScore = angleDiff(si.yaw, need[0]) + angleDiff(si.pitch, need[1]);
                if (angleScore > MAX_ANGLE_DEG) continue;

                double score = adjustedReach + angleScore * 0.1 + (dt * 0.5);
                if (isOccluded(si.eyePos, target)) score += 10.0;

                candidates.add(new Candidate(p, score));
            }
        }

        if (candidates.isEmpty()) return;

        candidates.sort(Comparator.comparingDouble(c -> c.score));
        Candidate best = candidates.get(0);
        if (best.score > BEST_SCORE_THRESHOLD) return;

        List<Candidate> close = new ArrayList<>();
        close.add(best);
        for (int i = 1; i < candidates.size(); i++) {
            if (candidates.get(i).score - best.score < 2.0) {
                close.add(candidates.get(i));
            } else break;
        }

        float dmg = delta / close.size();
        for (Candidate c : close) {
            addDamageToStats(c.player.getUniqueID(), dmg);
        }
    }

    private void addDamageToStats(UUID uuid, float dmg) {
        AttackStats s = stats.computeIfAbsent(uuid, k -> new AttackStats());
        if ("Unknown".equals(s.cachedName) && mc.theWorld != null) {
            EntityPlayer p = mc.theWorld.getPlayerEntityByUUID(uuid);
            if (p != null) s.cachedName = p.getName();
        }
        s.totalDamage += dmg;
    }

    private void cleanupOldSwingInfos(int tick) {
        for (LinkedList<SwingInfo> list : swingMap.values()) {
            list.removeIf(si -> (tick - si.tick) > SWING_WINDOW_TICKS + 20);
        }
    }

    @SubscribeEvent
    public void onRenderGui(RenderGameOverlayEvent.Text ev) {
        if (overlayMode == OverlayMode.OFF || stats.isEmpty()) return;

        if (overlayMode == OverlayMode.TEAM_ONLY) {
            Map<String, Double> teamTotals = stats.values().stream()
                    .collect(Collectors.groupingBy(
                            s -> s.teamName != null ? s.teamName : "Unknown",
                            Collectors.summingDouble(s -> s.totalDamage)
                    ));

            Map<String, String> teamPrefixMap = new HashMap<>();
            for (AttackStats s : stats.values()) {
                String team = s.teamName != null ? s.teamName : "Unknown";
                teamPrefixMap.putIfAbsent(team, s.teamPrefix);
            }

            List<Map.Entry<String, Double>> sorted = new ArrayList<>(teamTotals.entrySet());
            sorted.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

            int x = OVERLAY_X;
            int y = OVERLAY_Y;
            for (Map.Entry<String, Double> e : sorted) {
                String color = teamPrefixMap.getOrDefault(e.getKey(), "§f");
                mc.fontRendererObj.drawStringWithShadow(
                        String.format("%s%s §f(%.1f)", color, e.getKey(), e.getValue()),
                        x, y, 0xFFFFFF
                );
                y += LINE_HEIGHT;
            }
            return;
        }

        Map<String, List<AttackStats>> grouped = stats.values().stream()
                .collect(Collectors.groupingBy(s -> s.teamName != null ? s.teamName : "Unknown"));

        List<Map.Entry<String, List<AttackStats>>> teams = new ArrayList<>(grouped.entrySet());
        teams.sort((a, b) -> Double.compare(
                b.getValue().stream().mapToDouble(s -> s.totalDamage).sum(),
                a.getValue().stream().mapToDouble(s -> s.totalDamage).sum()
        ));

        int x = OVERLAY_X;
        int y = OVERLAY_Y;

        for (Map.Entry<String, List<AttackStats>> entry : teams) {
            List<AttackStats> members = entry.getValue();
            members.sort((a, b) -> Float.compare(b.totalDamage, a.totalDamage));

            double total = members.stream().mapToDouble(s -> s.totalDamage).sum();
            String prefix = members.get(0).teamPrefix;

            mc.fontRendererObj.drawStringWithShadow(
                    String.format("%s%s §f(%.1f)", prefix, entry.getKey(), total),
                    x, y, 0xFFFFFF
            );
            y += LINE_HEIGHT;

            for (AttackStats s : members) {
                mc.fontRendererObj.drawStringWithShadow(
                        String.format("  %s §f: %.1f", s.cachedName, s.totalDamage),
                        x, y, 0xFFFFFF
                );
                y += LINE_HEIGHT;
            }
            y += 2;
        }
    }

    private boolean isOccluded(Vec3 eye, EntityLivingBase target) {
        Vec3 center = new Vec3(
                target.posX,
                target.posY + target.getEyeHeight() * 0.5,
                target.posZ
        );
        try {
            return mc.theWorld.rayTraceBlocks(eye, center, false, true, false) != null;
        } catch (Exception ex) {
            return false;
        }
    }

    private double distancePointToAABB(Vec3 p, AxisAlignedBB bb) {
        double dx = Math.max(bb.minX - p.xCoord, Math.max(0, p.xCoord - bb.maxX));
        double dy = Math.max(bb.minY - p.yCoord, Math.max(0, p.yCoord - bb.maxY));
        double dz = Math.max(bb.minZ - p.zCoord, Math.max(0, p.zCoord - bb.maxZ));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private float[] getNeededRotations(Vec3 from, EntityLivingBase target) {
        double dx = target.posX - from.xCoord;
        double dy = (target.posY + target.getEyeHeight()) - from.yCoord;
        double dz = target.posZ - from.zCoord;
        double dist = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0F;
        float pitch = (float) (-(Math.atan2(dy, dist) * 180.0 / Math.PI));
        return new float[]{normalizeAngle(yaw), normalizeAngle(pitch)};
    }

    private float normalizeAngle(float a) {
        a %= 360.0F;
        if (a >= 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    private double angleDiff(double a, double b) {
        return Math.abs(normalizeAngle((float) (a - b)));
    }

    private static class SwingInfo {
        final int tick;
        final float yaw, pitch;
        final Vec3 eyePos;
        SwingInfo(int t, float y, float p, Vec3 pos) {
            tick = t;
            yaw = y;
            pitch = p;
            eyePos = pos;
        }
    }

    private static class Candidate {
        final EntityPlayer player;
        final double score;
        Candidate(EntityPlayer p, double s) {
            player = p;
            score = s;
        }
    }

    private static class AttackStats {
        float totalDamage = 0f;
        String cachedName = "Unknown";
        String teamPrefix = "§f";
        String teamName = "No Team";
    }
}
