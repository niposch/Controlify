package dev.isxander.controlify.ingame.aimassist;

import dev.isxander.controlify.config.settings.profile.AimAssistSettings;
import dev.isxander.controlify.server.ServerPolicies;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Optional, fair controller aim assist.
 * <ul>
 *     <li>Slowdown ("sticky friction") inside a soft bubble around a valid target, fading out when the stick is pushed hard.</li>
 *     <li>Gentle, capped rotational tracking that only acts while the player is actively moving or aiming.</li>
 *     <li>For ranged weapons the friction zone stretches from the target to where a projectile would need to be aimed
 *         (lead for target motion + drop), giving leeway when leading slow projectiles - it never aims for you.</li>
 * </ul>
 * No aimlock, no projectile/hitbox changes, strict line of sight. All positions are render-interpolated so the
 * assist is smooth per frame instead of stepping at 20 TPS. One instance per player input handler.
 */
public final class AimAssist {
    private static final int SELF_DEFENSE_TICKS = 80; // ~4s
    private static final float TRACKING_CAP = 0.5f;   // never follow more than half the target's angular motion
    private static final float MAX_NUDGE_PER_TICK = 6f; // degrees per tick
    private static final float ACQUIRE_CONE = 20f;
    private static final float LOYALTY_CONE = 28f;

    // projectile model (vanilla arrow / trident)
    private static final double PROJECTILE_DRAG = 0.99;
    private static final double PROJECTILE_GRAVITY = 0.05;
    private static final double MAX_FLIGHT_TICKS = 60.0;

    /**
     * @param slowdown multiplier [0..1] applied to look input
     * @param nudgeYaw degrees to add to yaw this frame
     * @param nudgePitch degrees to add to pitch this frame (positive looks down)
     */
    public record Result(float slowdown, float nudgeYaw, float nudgePitch) {
        public static final Result NONE = new Result(1f, 0f, 0f);
    }

    private int targetId = -1;
    private float lostTime;
    private float engage; // 0..1 fade-in of tracking
    private int lastAcquireTick = Integer.MIN_VALUE;
    private boolean hasPrevDir;
    private float prevYawTo, prevPitchTo;
    private float trackVelYaw, trackVelPitch; // smoothed target angular velocity, deg/tick
    private Vec3 targetVel = Vec3.ZERO;       // smoothed target velocity, blocks/tick

    public void reset() {
        targetId = -1;
        lostTime = 0;
        engage = 0;
        hasPrevDir = false;
        trackVelYaw = trackVelPitch = 0;
        targetVel = Vec3.ZERO;
    }

    private void dropTarget() {
        targetId = -1;
        engage = 0;
        hasPrevDir = false;
        trackVelYaw = trackVelPitch = 0;
        targetVel = Vec3.ZERO;
    }

    /**
     * @param stickMag   raw look stick magnitude [0..1]
     * @param stickX     raw look stick x (right positive)
     * @param stickY     raw look stick y (down positive)
     * @param moveMag    raw movement stick magnitude [0..1]
     * @param deltaTicks frame time in ticks
     */
    public Result update(
            AimAssistSettings settings, LocalPlayer player, float stickMag, float stickX, float stickY,
            float moveMag, float deltaTicks
    ) {
        AimAssistSettings.Effective cfg = settings.resolve();
        if (cfg == null || !ServerPolicies.AIM_ASSIST.get() || player.isSpectator() || !player.isAlive()) {
            reset();
            return Result.NONE;
        }

        ItemStack held = player.getMainHandItem();
        boolean ranged = isRangedWeapon(held);
        boolean weapon = ranged || isMeleeWeapon(held);
        boolean active = switch (cfg.context()) {
            case WEAPONS_AND_SELF_DEFENSE -> weapon || recentlyHurt(player);
            case WEAPONS_ONLY -> weapon;
            case RANGED_ONLY -> ranged;
            case ALWAYS -> true;
        };
        if (!active) {
            reset();
            return Result.NONE;
        }

        float pt = partialTick();
        float range = ranged ? cfg.rangedRange() : cfg.meleeRange();
        float zoom = zoomFactor(player);
        double projectileSpeed = ranged ? projectileSpeed(player, held) : 0;

        Vec3 eye = player.getEyePosition(pt);
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        Vec3 playerVel = player.getDeltaMovement();

        // --- keep the current target while it stays reasonable (target loyalty) ---
        Candidate chosen = null;
        if (targetId != -1) {
            var e = player.level().getEntity(targetId);
            if (e instanceof LivingEntity living && valid(cfg, player, living)) {
                Vec3 rawVel = living.position().subtract(living.getPosition(0f));
                targetVel = targetVel.lerp(rawVel, 1.0 - Math.exp(-deltaTicks / 3.0));
                Candidate c = evaluate(player, living, pt, eye, yaw, pitch, targetVel, playerVel, projectileSpeed);
                if (c.dist <= range * 1.15 && c.angular <= LOYALTY_CONE * zoom && c.visible) {
                    chosen = c;
                }
            }
            if (chosen == null) {
                lostTime += deltaTicks;
                if (lostTime > 6f) { // 0.3s grace before another target may take over
                    dropTarget();
                }
            } else {
                lostTime = 0;
            }
        }

        // --- acquire a new target (at most once per tick; costs a world query + raycasts) ---
        if (chosen == null && targetId == -1 && player.tickCount != lastAcquireTick) {
            lastAcquireTick = player.tickCount;
            float bestScore = Float.MAX_VALUE;
            List<LivingEntity> nearby = player.level().getEntitiesOfClass(
                    LivingEntity.class, player.getBoundingBox().inflate(range), e -> e != player);
            for (LivingEntity e : nearby) {
                if (!valid(cfg, player, e)) continue;
                Vec3 vel = e.position().subtract(e.getPosition(0f));
                Candidate c = evaluate(player, e, pt, eye, yaw, pitch, vel, playerVel, projectileSpeed);
                if (c.dist > range || c.angular > ACQUIRE_CONE * zoom || !c.visible) continue;
                float score = c.angular + 0.03f * (float) c.dist;
                if (score < bestScore) {
                    bestScore = score;
                    chosen = c;
                }
            }
            if (chosen != null) {
                targetId = chosen.entity.getId();
                targetVel = chosen.entity.position().subtract(chosen.entity.getPosition(0f));
                lostTime = 0;
                engage = 0;
                hasPrevDir = false;
            }
        }
        if (chosen == null) {
            hasPrevDir = false;
            return Result.NONE;
        }

        // --- slowdown (sticky friction) ---
        float bubble = Mth.clamp(chosen.halfAngle * 1.5f + 2.5f, 4f, 12f) * zoom + chosen.leadLength * 0.1f;
        bubble = Math.min(bubble, 16f);
        float slowdown = 1f;
        if (chosen.angular < bubble && cfg.slowdown() > 0f) {
            float falloff = 1f - smooth(chosen.angular / bubble);
            // strongest for fine adjustments, fades out when pushing hard to turn away
            float escape = 1f - smooth((stickMag - 0.55f) / 0.4f);
            slowdown = 1f - 0.55f * Math.min(cfg.slowdown(), 1f) * falloff * escape;
        }

        // --- tracking (rotational assist) ---
        float nudgeYaw = 0f, nudgePitch = 0f;
        if (hasPrevDir && deltaTicks > 0f) {
            // smoothed angular velocity of the target as seen from the eye (includes the player's own strafing)
            float instYaw = Mth.wrapDegrees(chosen.yawTo - prevYawTo) / deltaTicks;
            float instPitch = (chosen.pitchTo - prevPitchTo) / deltaTicks;
            float a = 1f - (float) Math.exp(-deltaTicks / 1.5f);
            trackVelYaw += (instYaw - trackVelYaw) * a;
            trackVelPitch += (instPitch - trackVelPitch) * a;

            boolean gate = moveMag > 0.2f || stickMag > 0.12f; // never an auto-turret while idle
            float yield = 1f;
            if (stickMag > 0.25f) {
                // yield when the stick pushes away from the target (look-space: yaw right+, pitch down+)
                float len = (float) Math.hypot(chosen.deltaYaw, chosen.deltaPitch);
                if (len > 0.25f) {
                    float dot = (stickX * chosen.deltaYaw + stickY * chosen.deltaPitch) / (len * stickMag);
                    if (dot < 0.2f) yield = Mth.clamp((dot + 0.2f) / 0.4f, 0f, 1f);
                }
            }
            engage = Math.min(1f, engage + deltaTicks / 4f);
            float factor = Math.min(cfg.tracking(), 1f) * TRACKING_CAP * engage * yield;
            if (gate && factor > 0f && chosen.angular < ACQUIRE_CONE * zoom) {
                float cap = MAX_NUDGE_PER_TICK * deltaTicks;
                nudgeYaw = Mth.clamp(trackVelYaw * deltaTicks * factor, -cap, cap);
                nudgePitch = Mth.clamp(trackVelPitch * deltaTicks * factor, -cap, cap);
            }
        }
        prevYawTo = chosen.yawTo;
        prevPitchTo = chosen.pitchTo;
        hasPrevDir = true;

        return new Result(slowdown, nudgeYaw, nudgePitch);
    }

    // ---------------------------------------------------------------------------------------------

    /**
     * @param angular    angular distance from the crosshair to the assist zone (point, or lead segment for ranged)
     * @param yawTo      world yaw towards the target's body (used for tracking)
     * @param deltaYaw   offset from crosshair to the zone's closest point, yaw (right positive)
     * @param leadLength angular length of the lead segment (0 for melee)
     */
    private record Candidate(LivingEntity entity, double dist, float angular, float yawTo, float pitchTo,
                             float deltaYaw, float deltaPitch, float halfAngle, float leadLength, boolean visible) {
    }

    private Candidate evaluate(
            LocalPlayer player, LivingEntity e, float pt, Vec3 eye, float yaw, float pitch,
            Vec3 targetVel, Vec3 playerVel, double projectileSpeed
    ) {
        Vec3 offset = e.getPosition(pt).subtract(e.position());
        Vec3 center = e.getBoundingBox().getCenter().add(offset);
        Vec3 head = e.getEyePosition(pt);
        Vec3 aim = new Vec3(center.x, Mth.lerp(0.6, center.y, head.y), center.z);
        Vec3 d = aim.subtract(eye);
        double dist = Math.max(d.length(), 0.3);

        float yawTo = yawTo(d);
        float pitchTo = pitchTo(d);
        float dYawA = Mth.wrapDegrees(yawTo - yaw);
        float dPitchA = pitchTo - pitch;

        float closeYaw = dYawA, closePitch = dPitchA;
        float leadLength = 0f;
        if (projectileSpeed > 0) {
            // where a projectile would have to be aimed: target motion during flight (relative to the shooter,
            // since projectiles inherit shooter velocity) plus gravity drop
            double t = flightTicks(dist, projectileSpeed);
            Vec3 rel = targetVel.subtract(playerVel.x, 0, playerVel.z);
            double drop = dropOver(t);
            Vec3 lead = aim.add(rel.scale(t)).add(0, drop, 0);
            Vec3 dl = lead.subtract(eye);
            float dYawB = Mth.wrapDegrees(yawTo(dl) - yaw);
            float dPitchB = pitchTo(dl) - pitch;
            // closest point of segment A->B to the crosshair (origin of look-space)
            float sx = dYawB - dYawA, sy = dPitchB - dPitchA;
            float len2 = sx * sx + sy * sy;
            float s = len2 < 1e-6f ? 0f : Mth.clamp(-(dYawA * sx + dPitchA * sy) / len2, 0f, 1f);
            closeYaw = dYawA + sx * s;
            closePitch = dPitchA + sy * s;
            leadLength = (float) Math.sqrt(len2);
        }
        float angular = (float) Math.hypot(closeYaw, closePitch);

        float size = Math.max(e.getBbWidth(), e.getBbHeight() * 0.6f);
        float halfAngle = (float) (Math.atan2(size * 0.5, dist) * Mth.RAD_TO_DEG);

        boolean visible = clear(player, eye, aim) || clear(player, eye, head) || clear(player, eye, center);
        return new Candidate(e, dist, angular, yawTo, pitchTo, closeYaw, closePitch, halfAngle, leadLength, visible);
    }

    private static float yawTo(Vec3 d) {
        return (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
    }

    private static float pitchTo(Vec3 d) {
        return (float) (-(Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG));
    }

    /** Ticks for a drag-affected projectile to cover {@code dist} blocks. */
    private static double flightTicks(double dist, double speed) {
        double ratio = dist * (1 - PROJECTILE_DRAG) / speed;
        if (ratio >= 0.95) return MAX_FLIGHT_TICKS;
        return Math.min(Math.log(1 - ratio) / Math.log(PROJECTILE_DRAG), MAX_FLIGHT_TICKS);
    }

    /** Vertical drop (blocks) after {@code t} ticks of gravity with drag. */
    private static double dropOver(double t) {
        double k = 1 - PROJECTILE_DRAG;
        return PROJECTILE_GRAVITY / k * (t - (1 - Math.pow(PROJECTILE_DRAG, t)) / k);
    }

    private static double projectileSpeed(LocalPlayer player, ItemStack held) {
        if (held.is(ItemTags.TRIDENT_ENCHANTABLE)) return 2.5;
        if (held.is(ItemTags.CROSSBOW_ENCHANTABLE)) return 3.15;
        if (player.isUsingItem() && player.getUseItem() == held) {
            // bows (vanilla and modded bow-likes): speed scales with draw
            return Math.max(BowItem.getPowerForTime(player.getTicksUsingItem()), 0.35f) * 3.0;
        }
        return 3.0;
    }

    private static float partialTick() {
        //? if >=1.21.2 {
        return Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
        //?} else {
        /*return Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true);
        *///?}
    }

    private static boolean clear(LocalPlayer player, Vec3 from, Vec3 to) {
        HitResult hit = player.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS;
    }

    private static boolean valid(AimAssistSettings.Effective cfg, LocalPlayer player, LivingEntity e) {
        if (e == player || !e.isAlive() || e.isSpectator() || e.isInvisibleTo(player)) return false;
        if (e instanceof Player other) {
            return cfg.targets() == AimAssistTargets.ALL_INCLUDING_PLAYERS
                    && ServerPolicies.AIM_ASSIST_PLAYERS.get()
                    && !other.isCreative();
        }
        if (!(e instanceof Mob mob)) return false;
        if (mob instanceof TamableAnimal tame && tame.isTame()) return false; // pets
        return switch (cfg.targets()) {
            case HOSTILES_ONLY -> mob instanceof Enemy
                    || (!isGolem(mob) && (mob.isAggressive() || (mob instanceof EnderMan em && em.isCreepy())));
            case ALL_MOBS, ALL_INCLUDING_PLAYERS -> !isGolem(mob) || mob instanceof Enemy;
        };
    }

    private static boolean isGolem(Mob mob) {
        return mob.getType() == EntityType.IRON_GOLEM || mob.getType() == EntityType.SNOW_GOLEM;
    }

    private static boolean recentlyHurt(LocalPlayer player) {
        LivingEntity attacker = player.getLastHurtByMob();
        return attacker != null && attacker.isAlive()
                && player.tickCount - player.getLastHurtByMobTimestamp() <= SELF_DEFENSE_TICKS;
    }

    /**
     * Ranged weapons without a hard-coded list: anything extending the projectile weapon base class
     * (vanilla and nearly all modded bows/crossbows), anything that can take bow/crossbow/trident
     * enchantments, or anything that uses the bow/crossbow draw animation.
     */
    public static boolean isRangedWeapon(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.getItem() instanceof ProjectileWeaponItem) return true;
        if (stack.is(ItemTags.BOW_ENCHANTABLE) || stack.is(ItemTags.CROSSBOW_ENCHANTABLE)
                || stack.is(ItemTags.TRIDENT_ENCHANTABLE)) return true;
        return switch (stack.getUseAnimation()) {
            case BOW, CROSSBOW -> true;
            default -> false;
        };
    }

    /**
     * Melee weapons without a hard-coded list: weapon tags/enchantability (modded weapons add themselves to
     * these so they can receive Sharpness etc.), or - as a fallback - any non-tool item that adds meaningful
     * main-hand attack damage.
     */
    public static boolean isMeleeWeapon(ItemStack stack) {
        if (stack.isEmpty()) return false;
        if (stack.is(ItemTags.SWORDS) || stack.is(ItemTags.AXES)
                || stack.is(ItemTags.WEAPON_ENCHANTABLE) || stack.is(ItemTags.SHARP_WEAPON_ENCHANTABLE)
                || stack.is(ItemTags.MACE_ENCHANTABLE)) return true;
        if (stack.is(ItemTags.PICKAXES) || stack.is(ItemTags.SHOVELS) || stack.is(ItemTags.HOES)) return false;
        return mainHandAttackBonus(stack) >= 2.5;
    }

    private static double mainHandAttackBonus(ItemStack stack) {
        ItemAttributeModifiers modifiers = stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        double[] total = {0};
        modifiers.forEach(EquipmentSlotGroup.MAINHAND, (attribute, modifier) -> {
            if (attribute.value() == Attributes.ATTACK_DAMAGE.value()
                    && modifier.operation() == AttributeModifier.Operation.ADD_VALUE) {
                total[0] += modifier.amount();
            }
        });
        return total[0];
    }

    /** Approximate FOV scale so the bubble/cone tighten while zoomed (bow draw / spyglass). */
    private static float zoomFactor(LocalPlayer player) {
        if (!player.isUsingItem()) return 1f;
        return switch (player.getUseItem().getUseAnimation()) {
            case SPYGLASS -> 0.25f;
            case BOW, CROSSBOW -> 0.7f;
            default -> 1f;
        };
    }

    private static float smooth(float t) {
        t = Mth.clamp(t, 0f, 1f);
        return t * t * (3f - 2f * t);
    }
}
