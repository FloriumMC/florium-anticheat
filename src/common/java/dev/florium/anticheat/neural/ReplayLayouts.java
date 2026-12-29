package dev.florium.anticheat.neural;

import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.api.neural.CrystalCapture;
import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.api.neural.XrayCapture;
import dev.florium.anticheat.checks.neural.anchor.AnchorInputFrame;

import java.util.List;

/** Only the archive reader knows which detector produced the original untagged replay records. */
public final class ReplayLayouts {
    public static final String UNTAGGED = AimCapture.TICK.detector();
    private ReplayLayouts() {}

    public static NeuralSchema replay(String detector, int version, int width, String schema) {
        if (UNTAGGED.equals(detector) && schema == null) {
            if (width == 0) return AimCapture.PACKETS;
            if (version >= 4 && width == AimCapture.TICK.channels().size())
                return version >= 5 ? AimCapture.PACKETS : AimCapture.TICK;
            return AimCapture.archivedSchema(width);
        }
        if ("crystal".equals(detector) && schema == null) return CrystalCapture.TICK;
        return recorded(detector, schema);
    }

    public static NeuralSchema recorded(String detector, String schema) {
        var layout = switch (detector) {
            case "aim" -> AimCapture.readSchema(schema);
            case "crystal" -> CrystalCapture.OMNI.version().equals(schema) ? CrystalCapture.OMNI : CrystalCapture.TICK;
            case "anchor" -> AnchorInputFrame.REPLAY;
            case "xray" -> XrayCapture.ROUTE;
            default -> NeuralCheckRegistry.require(detector).schema();
        };
        if (layout == null || !layout.version().equals(schema))
            throw new IllegalArgumentException("Unrecognized replay layout for " + detector);
        return layout;
    }

    public static int validatedWidth(String detector, int version, String schema, List<List<Double>> values) {
        int width = values == null ? 0 : values.size();
        // Pre-v4 Crystal files have no schema tag. Preserve playback, never fabricate missing fields.
        if ("crystal".equals(detector) && schema == null && (width == 8 || width == 20)) return width;
        var layout = replay(detector, version, width, schema);
        layout.validate(values);
        return layout.channels().size();
    }

    public static boolean requiresLegacyUpload(NeuralSchema schema) {
        return UNTAGGED.equals(schema.detector()) && !AimCapture.PACKETS.equals(schema);
    }
}
