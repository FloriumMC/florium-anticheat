package dev.florium.anticheat.predictionengine;

import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.platform.PlatformScheduler;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.BubbleColumn;
import org.bukkit.block.data.type.Ladder;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

final class CollisionResolver {
    private static final double EPS = 1e-7;
    private final BoundingBox body;
    private final List<BoundingBox> shapes;
    private List<BoundingBox> webs;
    private record Cell(int x, int y, int z) {}
    private final Map<Cell, Double> bounces = new HashMap<>();
    private final List<BoundingBox> liquids = new ArrayList<>();
    private BoundingBox scanned;
    private boolean available = true;
    double friction = 0.6F, speedFactor = 1, jumpFactor = 1, bounce;
    boolean ladder, scaffolding, water, submerged, lava, shallowLava, slime, honey, powder, weaving;
    int bubble;
    Vector stuck;
    final Vector current = new Vector();

    CollisionResolver(BoundingBox body, List<BoundingBox> shapes) {
        this(body, shapes, null);
    }

    CollisionResolver(BoundingBox body, List<BoundingBox> shapes, BoundingBox scanned) {
        this.scanned = scanned;
        this.body = body;
        this.shapes = shapes;
    }

    CollisionResolver(Location feet, double width, double height, boolean weaving) {
        this.weaving = weaving;
        var world = feet.getWorld();
        shapes = new ArrayList<>();
        double x = feet.getX(), y = feet.getY(), z = feet.getZ(), r = width / 2;
        body = new BoundingBox(x - r, y, z - r, x + r, y + height, z + r);
        if (!owned(world, body)) return;

        int fx = feet.getBlockX(), fy = feet.getBlockY(), fz = feet.getBlockZ();
        int below = floor(y - 0.5000001);
        var adapter = ServerCompatibility.get();
        var support = adapter.blockPhysics(world, fx, below, fz);
        var inside = adapter.blockPhysics(world, fx, fy, fz);
        if (support != null) {
            friction = support.friction();
            speedFactor = support.speedFactor();
            jumpFactor = support.jumpFactor();
            bounce = support.bounceRestitution();
            String name = world.getBlockAt(fx, below, fz).getType().name();
            slime = name.equals("SLIME_BLOCK");
            if (slime) bounce = 1;
            if (name.endsWith("_BED")) bounce = 0.66;
        }
        if (inside != null) {
            if (inside.speedFactor() != 1) speedFactor = inside.speedFactor();
            if (inside.jumpFactor() != 1) jumpFactor = inside.jumpFactor();
        }
        double liquidDepth = 0;
        int samples = 0;
        for (int bx = floor(body.getMinX() + EPS); bx <= floor(body.getMaxX() - EPS); bx++) {
            for (int bz = floor(body.getMinZ() + EPS); bz <= floor(body.getMaxZ() - EPS); bz++) {
                for (int by = Math.max(fy, world.getMinHeight());
                     by <= Math.min(world.getMaxHeight() - 1, floor(body.getMaxY() - EPS)); by++) {
                    Block block = world.getBlockAt(bx, by, bz);
                    if (block.getType().isAir()) continue;
                    String type = block.getType().name();
                    switch (type) {
                        case "SWEET_BERRY_BUSH" -> slow(0.8, 0.75);
                        case "POWDER_SNOW" -> { powder = true; slow(0.9, 1.5); }
                        case "HONEY_BLOCK" -> honey = true;
                        case "SCAFFOLDING" -> scaffolding = ladder = true;
                        case "LADDER", "VINE", "CAVE_VINES", "CAVE_VINES_PLANT",
                             "WEEPING_VINES", "WEEPING_VINES_PLANT", "TWISTING_VINES", "TWISTING_VINES_PLANT" -> ladder = true;
                    }
                    var data = block.getBlockData();
                    if (data instanceof TrapDoor door && door.isOpen() && by > world.getMinHeight()
                            && world.getBlockAt(bx, by - 1, bz).getBlockData() instanceof Ladder belowLadder
                            && belowLadder.getFacing() == door.getFacing()) ladder = true;
                    if (data instanceof BubbleColumn column) bubble = column.isDrag() ? -1 : 1;
                    boolean hot = type.equals("LAVA");
                    if (!hot && !type.equals("WATER") && !type.equals("BUBBLE_COLUMN")
                            && !type.contains("KELP") && !type.contains("SEAGRASS")
                            && !(data instanceof Waterlogged logged && logged.isWaterlogged())) continue;
                    int level = data instanceof Levelled fluid ? fluid.getLevel() : 0;
                    double surface = by + (level >= 8 ? 8 : 8 - level) / 9.0;
                    if (surface <= y + 0.001) continue;
                    liquidDepth = Math.max(liquidDepth, surface - y);
                    if (owned(world, body.clone().expand(1.01, 0.65, 1.01))) {
                        Vector flow = adapter.fluidFlow(world, bx, by, bz);
                        current.add(flow.multiply(liquidDepth < 0.4 ? liquidDepth : 1));
                        samples++;
                    }
                    lava |= hot;
                    water |= !hot;
                    submerged |= surface >= body.getMaxY() - 0.1111111;
                }
            }
        }
        shallowLava = lava && liquidDepth <= 0.4;
        if (samples > 0) current.multiply((water ? 0.014 : world.isUltraWarm() ? 0.007 : 0.0023333333333333335) / samples);
        if (water) speedFactor = 1;
    }

    private void slow(double horizontal, double vertical) {
        if (stuck == null) stuck = new Vector(horizontal, vertical, horizontal);
        else stuck = Vector.getMinimum(stuck, new Vector(horizontal, vertical, horizontal));
    }

    boolean available() { return available; }

    BoundingBox path(Vector move) {
        return body.clone().expandDirectional(move).expand(0.5, 1.5, 0.5);
    }

    // Finish all region-owned queries before publishing the frame to a worker.
    boolean capture(World world, Vector actual, double step) {
        double margin = water || lava ? 1.25 : 0.55;
        var area = body.clone().expandDirectional(actual).expand(margin, 0.85, margin);
        area.expandDirectional(0, Math.max(0, step), 0);
        if (step > 0.8) area.expandDirectional(0, -step, 0);
        if (!available || !owned(world, area)) return false;
        int x0 = floor(area.getMinX()), x1 = floor(area.getMaxX());
        int y0 = Math.max(world.getMinHeight(), floor(area.getMinY()) - 1);
        int y1 = Math.min(world.getMaxHeight() - 1, floor(area.getMaxY()));
        int z0 = floor(area.getMinZ()), z1 = floor(area.getMaxZ());
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    Block block = world.getBlockAt(x, y, z);
                    Material type = block.getType();
                    if (type.isAir()) continue;
                    if (block.isLiquid()) liquids.add(new BoundingBox(x, y, z, x + 1, y + 1, z + 1));
                    if (type == Material.SLIME_BLOCK) bounces.put(new Cell(x, y, z), 1.0);
                    else if (type.name().endsWith("_BED")) bounces.put(new Cell(x, y, z), 0.66);
                    if (type == Material.COBWEB) {
                        addWeb(x, y, z);
                        continue;
                    }
                    if (block.isPassable()) continue;
                    for (BoundingBox local : block.getCollisionShape().getBoundingBoxes()) {
                        BoundingBox shape = local.clone().shift(x, y, z);
                        if (shape.overlaps(area)) shapes.add(shape);
                    }
                }
            }
        }
        scanned = area;
        return true;
    }

    private boolean owned(World world, BoundingBox area) {
        int x0 = floor(area.getMinX()), x1 = floor(area.getMaxX());
        int y0 = Math.max(world.getMinHeight(), floor(area.getMinY()) - 1);
        int y1 = Math.min(world.getMaxHeight() - 1, floor(area.getMaxY()));
        int z0 = floor(area.getMinZ()), z1 = floor(area.getMaxZ());
        if (area.getWidthX() > 32 || area.getWidthZ() > 32 || area.getHeight() > 64
                || (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 4096) return available = false;
        for (int x = x0 >> 4; x <= x1 >> 4; x++) {
            for (int z = z0 >> 4; z <= z1 >> 4; z++) {
                if (!world.isChunkLoaded(x, z)
                        || !PlatformScheduler.isOwned(new Location(world, x << 4, y0, z << 4))) return available = false;
            }
        }
        return true;
    }

    void offset(Vector remainder, boolean glide) {
        if (glide) body.copy(pose(true));
        body.shift(remainder);
    }

    double landingBounce(Vector movement) {
        if (scanned == null || Math.abs(movement.getY()) < EPS) return bounce;
        int x = floor(body.getCenterX() + movement.getX());
        int y = floor(body.getMinY() + movement.getY() - EPS);
        int z = floor(body.getCenterZ() + movement.getZ());
        return bounces.getOrDefault(new Cell(x, y, z), 0.0);
    }

    private boolean scan(BoundingBox area) {
        // Never assume unobserved blocks are air or expand the snapshot from a worker.
        if (scanned != null && !scanned.contains(area)) available = false;
        return available;
    }

    boolean supportedAt(Vector offset) {
        return clip(body.clone().shift(offset), -0.00001, 1) > -0.00001;
    }

    boolean supported() {
        return clip(body, -0.00001, 1) > -0.00001;
    }

    boolean canSurface(Vector moved, Vector velocity) {
        BoundingBox target = body.clone().shift(moved).shift(velocity).shift(0, 0.6 - moved.getY(), 0);
        if (!scan(target.clone().expand(EPS))) return false;
        for (BoundingBox shape : shapes) if (shape.overlaps(target)) return false;
        for (BoundingBox liquid : liquids) if (liquid.overlaps(target)) return false;
        return true;
    }

    void addWeb(int x, int y, int z) {
        if (webs == null) webs = new ArrayList<>();
        webs.add(new BoundingBox(x, y, z, x + 1, y + 1, z + 1));
    }

    boolean scanMovement(Vector movement) {
        return scan(body.clone().expandDirectional(movement).expand(EPS));
    }

    boolean touchesWeb(Vector movement, boolean gliding, boolean modern) {
        if (webs == null || webs.isEmpty()) return false;
        BoundingBox box = pose(gliding).clone().expand(modern ? -1e-5F : -0.001);
        if (movement == null) return overlapsWeb(box);
        if (!modern) return overlapsWeb(box.shift(movement));
        double x = movement.getX(), y = movement.getY(), z = movement.getZ();
        if (overlapsWeb(box.clone().expandDirectional(0, y, 0))) return true;
        box.shift(0, y, 0);
        if (Math.abs(x) < Math.abs(z)) {
            return overlapsWeb(box.clone().expandDirectional(0, 0, z))
                    || overlapsWeb(box.shift(0, 0, z).expandDirectional(x, 0, 0));
        }
        return overlapsWeb(box.clone().expandDirectional(x, 0, 0))
                || overlapsWeb(box.shift(x, 0, 0).expandDirectional(0, 0, z));
    }

    private boolean overlapsWeb(BoundingBox box) {
        for (BoundingBox web : webs) if (web.overlaps(box)) return true;
        return false;
    }

    private BoundingBox pose(boolean gliding) {
        if (gliding && body.getHeight() > body.getWidthX()) {
            return new BoundingBox(body.getMinX(), body.getMinY(), body.getMinZ(),
                    body.getMaxX(), body.getMinY() + body.getWidthX(), body.getMaxZ());
        }
        return body;
    }

    Vector move(Vector request, boolean grounded, double step, boolean sneak, boolean gliding) {
        BoundingBox pose = pose(gliding);
        BoundingBox area = pose.clone().expandDirectional(request).expand(EPS);
        if (step > 0) area.expandDirectional(0, step, 0);
        if (sneak) area.expandDirectional(0, -step - EPS, 0);
        if (!scan(area)) return new Vector();
        Vector desired = sneak && grounded && request.getY() <= 0 && step > 0 ? backOff(request, step) : request;
        Vector movement = resolve(pose, desired);
        boolean landed = desired.getY() < 0 && movement.getY() != desired.getY();
        if (step <= 0 || !grounded && !landed
                || movement.getX() == desired.getX() && movement.getZ() == desired.getZ()) return movement;
        double drop = landed ? movement.getY() : 0;
        BoundingBox base = pose.clone().shift(0, drop, 0);
        BoundingBox path = base.clone().expandDirectional(desired.getX(), step, desired.getZ());
        var heights = new TreeSet<Double>();
        for (BoundingBox shape : shapes) {
            if (!shape.overlaps(path)) continue;
            double low = shape.getMinY() - base.getMinY(), high = shape.getMaxY() - base.getMinY();
            if (low > EPS && low <= step + EPS) heights.add(low);
            if (high > EPS && high <= step + EPS) heights.add(high);
        }
        for (double rise : heights) {
            Vector attempt = resolve(base, desired.clone().setY(rise));
            if (horizontal(attempt) > horizontal(movement) + EPS) return attempt.setY(attempt.getY() + drop);
        }
        return movement;
    }

    private Vector backOff(Vector request, double step) {
        double x = request.getX(), z = request.getZ();
        while (x != 0 && unsupported(x, 0, step)) x = reduce(x);
        while (z != 0 && unsupported(0, z, step)) z = reduce(z);
        while (x != 0 && z != 0 && unsupported(x, z, step)) {
            x = reduce(x);
            z = reduce(z);
        }
        return new Vector(x, request.getY(), z);
    }

    private boolean unsupported(double x, double z, double step) {
        return clip(body.clone().shift(x, 0, z), -step - EPS, 1) == -step - EPS;
    }

    private Vector resolve(BoundingBox start, Vector desired) {
        double y = clip(start, desired.getY(), 1);
        BoundingBox moved = start.clone().shift(0, y, 0);
        double x = desired.getX(), z = desired.getZ();
        if (Math.abs(x) < Math.abs(z)) {
            z = clip(moved, z, 2);
            x = clip(moved.shift(0, 0, z), x, 0);
        } else {
            x = clip(moved, x, 0);
            z = clip(moved.shift(x, 0, 0), z, 2);
        }
        return new Vector(x, y, z);
    }

    private double clip(BoundingBox b, double delta, int axis) {
        if (Math.abs(delta) < EPS) return 0;
        for (BoundingBox s : shapes) {
            if (axis != 0 && (b.getMaxX() <= s.getMinX() + EPS || b.getMinX() >= s.getMaxX() - EPS)
                    || axis != 1 && (b.getMaxY() <= s.getMinY() + EPS || b.getMinY() >= s.getMaxY() - EPS)
                    || axis != 2 && (b.getMaxZ() <= s.getMinZ() + EPS || b.getMinZ() >= s.getMaxZ() - EPS)) continue;
            double gap = switch (axis) {
                case 0 -> delta > 0 ? s.getMinX() - b.getMaxX() : b.getMinX() - s.getMaxX();
                case 1 -> delta > 0 ? s.getMinY() - b.getMaxY() : b.getMinY() - s.getMaxY();
                default -> delta > 0 ? s.getMinZ() - b.getMaxZ() : b.getMinZ() - s.getMaxZ();
            };
            if (gap >= -EPS && gap < Math.abs(delta)) {
                if (gap <= 0) return 0;
                delta = Math.copySign(gap, delta);
            }
        }
        return delta;
    }

    private static double reduce(double x) { return Math.abs(x) <= 0.05 ? 0 : x - Math.copySign(0.05, x); }
    private static double horizontal(Vector v) { return v.getX() * v.getX() + v.getZ() * v.getZ(); }
    private static int floor(double x) { return (int) Math.floor(x); }
}
