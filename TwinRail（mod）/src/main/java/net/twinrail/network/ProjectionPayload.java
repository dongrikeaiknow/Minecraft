package net.twinrail.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.client.ClientHooks;

/**
 * Block ghost positions of the active route within a short radius of the player, for the client-side build
 * projection. kind 0 = rail, 1 = bridge guardrail fence; the dimension is the sender's dimension.
 */
public record ProjectionPayload(int[] x, int[] y, int[] z, int[] kind, String dimension)
		implements CustomPacketPayload {
	public static final Type<ProjectionPayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "projection"));
	private static final int MAX_BLOCKS = 2000;
	public static final StreamCodec<RegistryFriendlyByteBuf, ProjectionPayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, ProjectionPayload p) -> {
				buf.writeUtf(p.dimension == null ? "" : p.dimension);
				int n = Math.min(p.x.length, MAX_BLOCKS);
				buf.writeVarInt(n);
				int prevX = 0;
				int prevY = 0;
				int prevZ = 0;
				for (int i = 0; i < n; i++) {
					buf.writeVarInt(p.x[i] - prevX);
					buf.writeVarInt(p.y[i] - prevY);
					buf.writeVarInt(p.z[i] - prevZ);
					buf.writeVarInt(p.kind[i]);
					prevX = p.x[i];
					prevY = p.y[i];
					prevZ = p.z[i];
				}
			},
			buf -> {
				String dimension = buf.readUtf();
				int n = buf.readVarInt();
				int[] x = new int[n];
				int[] y = new int[n];
				int[] z = new int[n];
				int[] kind = new int[n];
				int px = 0;
				int py = 0;
				int pz = 0;
				for (int i = 0; i < n; i++) {
					px += buf.readVarInt();
					py += buf.readVarInt();
					pz += buf.readVarInt();
					x[i] = px;
					y[i] = py;
					z[i] = pz;
					kind[i] = buf.readVarInt();
				}
				return new ProjectionPayload(x, y, z, kind, dimension);
			});

	public static ProjectionPayload empty(String dimension) {
		return new ProjectionPayload(new int[0], new int[0], new int[0], new int[0], dimension);
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(ProjectionPayload payload, IPayloadContext context) {
		context.enqueueWork(() -> ClientHooks.acceptProjection(payload));
	}
}
