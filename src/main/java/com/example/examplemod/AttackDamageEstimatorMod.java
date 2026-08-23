package com.example.examplemod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.item.ItemBow;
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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.*;
import java.util.stream.Collectors;

@Mod(modid = "mwdamagedealt", name = "MegaWalls DamageDealt", version = "1.1", clientSideOnly = true)
public class AttackDamageEstimatorMod {

    private static final int SWING_WINDOW_TICKS = 6;
    private static final double MAX_REACH = 4.5;
    private static final double MAX_REACH_PLAYER = 5.5;
    private static final double HIT_REACH_BONUS = 0.35;
    private static final double MAX_ANGLE_DEG = 90.0;
    private static final double BEST_SCORE_THRESHOLD = 17.0;
    private static final int GRACE_PERIOD_TICKS = 600;

    // Bow tracking
    private static final boolean ENABLE_BOW_TRACKING = true;
    private static final double ARROW_SPAWN_RADIUS = 2.0;
    private static final double ARROW_AIM_DOT = 0.90;
    private static final double ARROW_HIT_RADIUS = 3.0;
    private static final int ARROW_HIT_WINDOW_TICKS = 4;

    /**
     * Overlay position, stored as a fraction of the screen rather than a pixel
     * count, so it stays where the player put it across resolution and GUI
     * scale changes. The point is the top-left corner of the block.
     */
    static final float DEFAULT_OVERLAY_X = 0.01f;
    static final float DEFAULT_OVERLAY_Y = 0.04f;
    static final int LINE_HEIGHT = 10;

    private static final int RESET_HOLD_TICKS = 20;

    private static final int PARTY_MSG_MAX = 240;
    private static final int PARTY_COOLDOWN_TICKS = 60;
    /** Chat channel the report is sent to. "/pc" = party chat. */
    private static final String REPORT_CHANNEL = "/pc";

    private int resetKeyHoldTicks = 0;
    private boolean resetTriggered = false;
    private int partyCooldown = 0;

    private final Minecraft mc = Minecraft.getMinecraft();

    private final Map<UUID, LinkedList<SwingInfo>> swingMap = new HashMap<>();
    private final Map<UUID, Float> prevHealth = new HashMap<>();
    private final Map<UUID, Float> prevAbsorption = new HashMap<>();
    private final Map<Integer, ArrowTrack> arrows = new HashMap<>();
    private final List<ArrowHit> recentArrowHits = new ArrayList<>();
    private final Map<UUID, AttackStats> stats = new HashMap<>();
    private final Map<UUID, Integer> offlineTicker = new HashMap<>();
    private final Map<String, String> colorNameMap = new HashMap<>();

    private KeyBinding toggleOverlayKey;
    private KeyBinding resetKey;
    private KeyBinding reportKey;
    private KeyBinding positionKey;

    private enum OverlayMode { OFF, ALL, TEAM_ONLY }
    private OverlayMode overlayMode = OverlayMode.TEAM_ONLY;

    float overlayX = DEFAULT_OVERLAY_X;
    float overlayY = DEFAULT_OVERLAY_Y;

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
        reportKey = new KeyBinding("Report damage to chat", Keyboard.KEY_K, "attackdamageest");
        positionKey = new KeyBinding("Move ADE Overlay", Keyboard.KEY_P, "attackdamageest");
        ClientRegistry.registerKeyBinding(toggleOverlayKey);
        ClientRegistry.registerKeyBinding(resetKey);
        ClientRegistry.registerKeyBinding(reportKey);
        ClientRegistry.registerKeyBinding(positionKey);
        loadConfig();
    }

    @SubscribeEvent
    public void onChat(ClientChatReceivedEvent event) {
        if (event.message == null) return;

        String msg = event.message.getUnformattedText();

        if (msg.contains("All withers are dead! 1 second until deathmatch!")) {
            resetAll();
            sendChat("§cAuto reset (Deathmatch)");
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent ev) {
        if (ev.phase != TickEvent.Phase.END) return;
        if (mc.theWorld == null) return;

        handleInput();

        if (partyCooldown > 0) partyCooldown--;

        int tick = (int) (mc.theWorld.getTotalWorldTime() & Integer.MAX_VALUE);

        ensureStatsForCurrentPlayers();
        updatePlayerInfos();
        manageOfflinePlayers();

        for (EntityPlayer p : mc.theWorld.playerEntities) {
            detectAndRecordSwing(p, tick);
        }

        if (ENABLE_BOW_TRACKING) updateArrows(tick);

        Set<UUID> loadedPlayers = new HashSet<>();
        for (Entity e : mc.theWorld.loadedEntityList) {
            // Mega Walls only cares about damage dealt to players.
            if (!(e instanceof EntityPlayer)) continue;
            EntityPlayer living = (EntityPlayer) e;
            UUID id = living.getUniqueID();
            loadedPlayers.add(id);

            float curHealth = living.getHealth();
            float curAbs = living.getAbsorptionAmount();

            Float prevH = prevHealth.get(id);
            Float prevA = prevAbsorption.get(id);

            // First sighting (or first sighting after re-entering tracking range):
            // seed only, never diff against a value from before the entity was gone.
            if (prevH != null && prevA != null) {
                float dHealth = prevH - curHealth;
                float dAbs = prevA - curAbs;
                float delta = Math.max(0f, dHealth) + Math.max(0f, dAbs);

                // An absorption-only drop is also what an expiring absorption effect
                // looks like, so require a hurt animation before counting it.
                boolean absorptionOnly = dHealth <= 0.001f;
                if (delta > 0.001f && (!absorptionOnly || living.hurtTime > 0)) {
                    handleHealthDecrease(living, delta, tick);
                }
            }

            prevHealth.put(id, curHealth);
            prevAbsorption.put(id, curAbs);
        }

        // Drop snapshots of players that left tracking range; otherwise the HP they
        // lost while out of range shows up as one huge fake hit when they come back.
        prevHealth.keySet().retainAll(loadedPlayers);
        prevAbsorption.keySet().retainAll(loadedPlayers);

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

        if (positionKey.isPressed()) {
            mc.displayGuiScreen(new GuiOverlayPosition(this));
            return;
        }

        if (reportKey.isPressed()) {
            if (partyCooldown > 0) {
                sendChat("§7Wait a moment before sending again.");
            } else if (reportDamage()) {
                partyCooldown = PARTY_COOLDOWN_TICKS;
            }
        }

        if (resetKey.isKeyDown()) {
            resetKeyHoldTicks++;
            if (!resetTriggered && resetKeyHoldTicks >= RESET_HOLD_TICKS) {
                resetAll();
                sendChat("§eStats reset (hold)");
                resetTriggered = true;
            }
        } else {
            resetKeyHoldTicks = 0;
            resetTriggered = false;
        }
    }

    private void resetAll() {
        stats.clear();
        offlineTicker.clear();
        swingMap.clear();
        prevHealth.clear();
        prevAbsorption.clear();
        arrows.clear();
        recentArrowHits.clear();
    }

    /**
     * Sends the current per-team damage totals to chat.
     * Returns true if a message was actually sent.
     */
    private boolean reportDamage() {
        if (mc.thePlayer == null) return false;

        Map<String, Double> teamTotals = new HashMap<>();
        for (AttackStats s : stats.values()) {
            if (s.totalDamage <= 0f) continue;
            String team = (s.teamName != null) ? s.teamName : "Unknown";
            Double cur = teamTotals.get(team);
            teamTotals.put(team, (cur == null ? 0.0 : cur) + s.totalDamage);
        }

        if (teamTotals.isEmpty()) {
            sendChat("§7No damage recorded yet.");
            return false;
        }

        List<Map.Entry<String, Double>> sorted = new ArrayList<>(teamTotals.entrySet());
        sorted.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

        StringBuilder msg = new StringBuilder("MW dmg:");
        boolean first = true;
        for (Map.Entry<String, Double> e : sorted) {
            String part = e.getKey() + " " + String.format("%.0f", e.getValue());
            if (msg.length() + part.length() + 3 > PARTY_MSG_MAX) break;
            msg.append(first ? " " : " | ").append(part);
            first = false;
        }
        if (first) return false;

        mc.thePlayer.sendChatMessage(REPORT_CHANNEL + " " + msg.toString());
        return true;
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
                // Keep anyone who already contributed damage, otherwise team totals
                // silently shrink when a player dies out, rejoins or is kicked.
                if (entry.getValue().totalDamage > 0f) continue;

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

    /**
     * Follows every arrow currently in tracking range and turns "arrow vanished
     * while still flying" into a hit event that handleHealthDecrease can consume.
     */
    private void updateArrows(int tick) {
        Set<Integer> alive = new HashSet<>();

        for (Entity e : mc.theWorld.loadedEntityList) {
            if (!(e instanceof EntityArrow)) continue;
            EntityArrow arrow = (EntityArrow) e;
            int id = arrow.getEntityId();
            alive.add(id);

            ArrowTrack t = arrows.get(id);
            if (t == null) {
                t = new ArrowTrack();
                t.shooter = identifyShooter(arrow);
                arrows.put(id, t);
            }
            t.lastPos = new Vec3(arrow.posX, arrow.posY, arrow.posZ);
            t.motionX = arrow.motionX;
            t.motionY = arrow.motionY;
            t.motionZ = arrow.motionZ;
            // EntityArrow.inGround is private in 1.8, but a stuck arrow has no motion.
            t.stuck = (arrow.motionX * arrow.motionX
                    + arrow.motionY * arrow.motionY
                    + arrow.motionZ * arrow.motionZ) < 0.001;
            t.lastSeenTick = tick;
        }

        Iterator<Map.Entry<Integer, ArrowTrack>> it = arrows.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, ArrowTrack> en = it.next();
            if (alive.contains(en.getKey())) continue;
            ArrowTrack t = en.getValue();
            it.remove();

            // Gone from one tick to the next while still in flight -> it hit something.
            // An arrow that merely left tracking range also disappears, but then no
            // health drop follows nearby and the event just expires unused.
            if (t.stuck || t.lastPos == null) continue;
            if ((tick - t.lastSeenTick) > 1) continue;

            Vec3 to = t.lastPos.addVector(t.motionX, t.motionY, t.motionZ);
            recentArrowHits.add(new ArrowHit(t.shooter, t.lastPos, to, tick));
        }

        Iterator<ArrowHit> hi = recentArrowHits.iterator();
        while (hi.hasNext()) {
            if ((tick - hi.next().tick) > ARROW_HIT_WINDOW_TICKS) hi.remove();
        }
    }

    /**
     * Returns the shooter's UUID, or null when it cannot be established.
     * Null must stay null: guessing here would credit a random nearby player for
     * an arrow fired from outside tracking range.
     */
    private UUID identifyShooter(EntityArrow arrow) {
        try {
            // 1.8 fills this in from the spawn packet whenever the shooter entity
            // is itself loaded on the client.
            if (arrow.shootingEntity instanceof EntityPlayer) {
                return arrow.shootingEntity.getUniqueID();
            }
        } catch (Exception ignored) {}

        // Fallback: an arrow caught on its very first tick starts at the shooter's
        // eyes and travels along their look vector.
        double motionSq = arrow.motionX * arrow.motionX
                + arrow.motionY * arrow.motionY
                + arrow.motionZ * arrow.motionZ;
        if (motionSq < 0.001) return null;

        Vec3 dir = new Vec3(arrow.motionX, arrow.motionY, arrow.motionZ).normalize();
        Vec3 spawn = new Vec3(arrow.posX, arrow.posY, arrow.posZ);

        UUID best = null;
        double bestScore = Double.MAX_VALUE;

        for (EntityPlayer p : mc.theWorld.playerEntities) {
            Vec3 eye = p.getPositionEyes(1.0f);
            double dist = eye.distanceTo(spawn);
            if (dist > ARROW_SPAWN_RADIUS) continue;

            Vec3 look = p.getLookVec();
            if (look == null) continue;
            if (look.dotProduct(dir) < ARROW_AIM_DOT) continue;

            double score = dist;
            try {
                if (p.getHeldItem() != null && p.getHeldItem().getItem() instanceof ItemBow) {
                    score -= 1.0;
                }
            } catch (Exception ignored) {}

            if (score < bestScore) {
                bestScore = score;
                best = p.getUniqueID();
            }
        }
        return best;
    }

    /** Finds and consumes an unused arrow hit that lines up with this target. */
    private ArrowHit consumeArrowHit(EntityLivingBase target, int tick) {
        AxisAlignedBB bb = target.getEntityBoundingBox().expand(0.3, 0.3, 0.3);
        ArrowHit best = null;
        double bestDist = Double.MAX_VALUE;

        for (ArrowHit h : recentArrowHits) {
            if (h.used) continue;
            int dt = tick - h.tick;
            if (dt < 0 || dt > ARROW_HIT_WINDOW_TICKS) continue;

            double d = Math.min(distancePointToAABB(h.from, bb), distancePointToAABB(h.to, bb));
            if (d > ARROW_HIT_RADIUS) continue;
            if (d < bestDist) {
                bestDist = d;
                best = h;
            }
        }

        if (best != null) best.used = true;
        return best;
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
        if (ENABLE_BOW_TRACKING) {
            ArrowHit hit = consumeArrowHit(target, tick);
            if (hit != null) {
                // Shooter unknown (fired from outside tracking range): drop the damage
                // rather than let the melee scoring below hand it to a bystander.
                if (hit.shooter != null && !hit.shooter.equals(target.getUniqueID())) {
                    addDamageToStats(hit.shooter, delta);
                }
                return;
            }
        }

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
        if (overlayMode == OverlayMode.OFF) return;

        List<String> lines = buildOverlayLines();
        if (lines.isEmpty()) return;

        ScaledResolution sr = new ScaledResolution(mc);
        int[] box = overlayBounds(sr, lines);
        drawOverlayLines(lines, box[0], box[1], box[2], isRightAligned(sr, box));
    }

    /**
     * The overlay as a flat list of lines, in draw order. An empty string is a
     * blank spacer. Building the text separately from drawing it is what lets
     * the position screen preview the real thing.
     */
    List<String> buildOverlayLines() {
        List<String> out = new ArrayList<String>();
        if (stats.isEmpty()) return out;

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

            for (Map.Entry<String, Double> e : sorted) {
                String color = teamPrefixMap.getOrDefault(e.getKey(), "§f");
                out.add(String.format("%s%s §f(%.1f)", color, e.getKey(), e.getValue()));
            }
            return out;
        }

        Map<String, List<AttackStats>> grouped = stats.values().stream()
                .collect(Collectors.groupingBy(s -> s.teamName != null ? s.teamName : "Unknown"));

        List<Map.Entry<String, List<AttackStats>>> teams = new ArrayList<>(grouped.entrySet());
        teams.sort((a, b) -> Double.compare(
                b.getValue().stream().mapToDouble(s -> s.totalDamage).sum(),
                a.getValue().stream().mapToDouble(s -> s.totalDamage).sum()
        ));

        boolean first = true;
        for (Map.Entry<String, List<AttackStats>> entry : teams) {
            if (!first) out.add("");
            first = false;

            List<AttackStats> members = entry.getValue();
            members.sort((a, b) -> Float.compare(b.totalDamage, a.totalDamage));

            double total = members.stream().mapToDouble(s -> s.totalDamage).sum();
            String prefix = members.get(0).teamPrefix;

            out.add(String.format("%s%s §f(%.1f)", prefix, entry.getKey(), total));
            for (AttackStats s : members) {
                out.add(String.format("  %s §f: %.1f", s.cachedName, s.totalDamage));
            }
        }
        return out;
    }

    void drawOverlayLines(List<String> lines, int x, int y, int width, boolean rightAligned) {
        for (String line : lines) {
            if (!line.isEmpty()) {
                int lineX = rightAligned
                        ? x + width - mc.fontRendererObj.getStringWidth(line)
                        : x;
                mc.fontRendererObj.drawStringWithShadow(line, lineX, y, 0xFFFFFF);
            }
            y += LINE_HEIGHT;
        }
    }

    /** {x, y, width, height} of the overlay block, clamped inside the screen. */
    int[] overlayBounds(ScaledResolution sr, List<String> lines) {
        int width = 0;
        for (String line : lines) {
            width = Math.max(width, mc.fontRendererObj.getStringWidth(line));
        }
        int height = lines.size() * LINE_HEIGHT;

        int screenW = sr.getScaledWidth();
        int screenH = sr.getScaledHeight();

        int x = Math.round(overlayX * screenW);
        int y = Math.round(overlayY * screenH);
        x = Math.max(0, Math.min(x, screenW - width));
        y = Math.max(0, Math.min(y, screenH - height));

        return new int[]{x, y, width, height};
    }

    /**
     * Text on the right half is right-aligned, so a block parked against the
     * right edge keeps a straight edge there instead of a ragged one.
     */
    boolean isRightAligned(ScaledResolution sr, int[] box) {
        return box[0] + box[2] / 2 > sr.getScaledWidth() / 2;
    }

    void setOverlayPos(float fx, float fy) {
        overlayX = clamp01(fx);
        overlayY = clamp01(fy);
    }

    void resetOverlayPos() {
        overlayX = DEFAULT_OVERLAY_X;
        overlayY = DEFAULT_OVERLAY_Y;
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }

    private File configFile() {
        return new File(mc.mcDataDir, "config/mwdamagedealt.properties");
    }

    private void loadConfig() {
        File file = configFile();
        if (!file.isFile()) return;

        Properties props = new Properties();
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            props.load(in);
            overlayX = clamp01(Float.parseFloat(
                    props.getProperty("overlayX", String.valueOf(DEFAULT_OVERLAY_X))));
            overlayY = clamp01(Float.parseFloat(
                    props.getProperty("overlayY", String.valueOf(DEFAULT_OVERLAY_Y))));
        } catch (Exception e) {
            resetOverlayPos();
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    void saveConfig() {
        File file = configFile();
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;

        Properties props = new Properties();
        props.setProperty("overlayX", String.valueOf(overlayX));
        props.setProperty("overlayY", String.valueOf(overlayY));

        OutputStream out = null;
        try {
            out = new FileOutputStream(file);
            props.store(out, "MegaWalls DamageDealt - overlay position, as a fraction of the screen");
        } catch (Exception ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) { }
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

    private static class ArrowTrack {
        UUID shooter;
        Vec3 lastPos;
        double motionX, motionY, motionZ;
        boolean stuck;
        int lastSeenTick;
    }

    private static class ArrowHit {
        final UUID shooter;
        final Vec3 from, to;
        final int tick;
        boolean used = false;
        ArrowHit(UUID shooter, Vec3 from, Vec3 to, int tick) {
            this.shooter = shooter;
            this.from = from;
            this.to = to;
            this.tick = tick;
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
