package com.demonawakening.client;

import com.demonawakening.DemonAwakening;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** ฝั่งไคลเอนต์: รับแพ็กเก็ต, วาด HUD, สร้างเอฟเฟกต์ */
public class DemonAwakeningClient implements ClientModInitializer {

	public static final Set<UUID> ACTIVE = new HashSet<>();   // ผู้เล่นที่พลังกำลังทำงาน
	static boolean contract;   // ยอมรับสัญญาแล้ว (แสดงกล่องนับ)
	static int kills;
	static int flashTicks;
	static int tickCount;
	public static KeyBinding TOGGLE_KEY;
	public static KeyBinding DASH_KEY;
	static int dashCd;

	/** ลำแสงเลเซอร์สีแดงที่ทิ้งไว้ตอนพุ่ง */
	public static class Beam {
		public final Vec3d start, dir; public final double len; public int age;
		Beam(Vec3d start, Vec3d dir, double len) { this.start = start; this.dir = dir; this.len = len; }
	}
	public static final List<Beam> BEAMS = new ArrayList<>();
	public static final int BEAM_LIFE = 14;

	/** วงเวทบนพื้นที่จุดที่จะวาบไป */
	public static class Mark {
		public final Vec3d pos; public int age;
		Mark(Vec3d pos) { this.pos = pos; }
	}
	public static final List<Mark> MARKS = new ArrayList<>();
	public static final int MARK_LIFE = 40;
	private static final Random RNG = new Random();

	@Override
	public void onInitializeClient() {
		ClientPlayNetworking.registerGlobalReceiver(DemonAwakening.S2C_PROMPT, (client, handler, buf, sender) ->
			client.execute(() -> client.setScreen(new DemonScreen(DemonScreen.Mode.PROMPT, true))));

		ClientPlayNetworking.registerGlobalReceiver(DemonAwakening.S2C_STATE, (client, handler, buf, sender) -> {
			UUID u = buf.readUuid(); boolean on = buf.readBoolean();
			client.execute(() -> { if (on) ACTIVE.add(u); else ACTIVE.remove(u); });
		});

		ClientPlayNetworking.registerGlobalReceiver(DemonAwakening.S2C_SELF, (client, handler, buf, sender) -> {
			boolean acc = buf.readBoolean(); int k = buf.readInt(); boolean killedNow = buf.readBoolean();
			client.execute(() -> { contract = acc; kills = k; if (killedNow) flashTicks = 30; });
		});

		ClientPlayNetworking.registerGlobalReceiver(DemonAwakening.S2C_DASH, (client, handler, buf, sender) -> {
			Vec3d st = new Vec3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
			Vec3d dir = new Vec3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
			double len = buf.readDouble();
			Vec3d ground = new Vec3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
			client.execute(() -> { BEAMS.add(new Beam(st, dir, len)); MARKS.add(new Mark(ground)); });
		});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			ACTIVE.clear(); BEAMS.clear(); MARKS.clear(); dashCd = 0; contract = false; kills = 0; flashTicks = 0;
		});

		TOGGLE_KEY = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.demon_awakening.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_R, "category.demon_awakening"));

		DASH_KEY = KeyBindingHelper.registerKeyBinding(new KeyBinding(
			"key.demon_awakening.dash", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, "category.demon_awakening"));

		ClientTickEvents.END_CLIENT_TICK.register(this::tick);
		HudRenderCallback.EVENT.register(DemonAwakeningClient::renderHud);
		WorldRenderEvents.AFTER_ENTITIES.register(DemonEffects::renderEyes);
	}

	private void tick(MinecraftClient mc) {
		// ปุ่มเปิด/ปิดพลัง (ปลดล็อกเมื่อยอมรับ + ฆ่าครบ 66) → เด้งหน้าต่างระบบพร้อมคำสุ่ม
		while (TOGGLE_KEY.wasPressed()) {
			if (mc.player != null && mc.currentScreen == null && contract && kills >= DemonAwakening.KILL_GOAL) {
				boolean on = ACTIVE.contains(mc.player.getUuid());
				if (on) {   // ปิดพลัง: ไม่มีหน้าต่าง หายไปเฉยๆ
					PacketByteBuf b = PacketByteBufs.create();
					b.writeBoolean(false);
					ClientPlayNetworking.send(DemonAwakening.C2S_TOGGLE, b);
				} else {    // เปิดพลัง: เด้งหน้าต่างพร้อมคำสุ่ม
					mc.setScreen(new DemonScreen(DemonScreen.Mode.TOGGLE, true));
				}
			}
		}
		// สกิลวาป: วงเวทที่จุดหมาย + วาปไปที่นั่น
		if (dashCd > 0) dashCd--;
		while (DASH_KEY.wasPressed()) {
			if (mc.player != null && mc.currentScreen == null && ACTIVE.contains(mc.player.getUuid()) && dashCd <= 0) {
				ClientPlayNetworking.send(DemonAwakening.C2S_DASH, PacketByteBufs.create());
				dashCd = DemonAwakening.DASH_COOLDOWN;
			}
		}
		ClientWorld world = mc.world;
		if (world == null) return;
		tickCount++;
		if (flashTicks > 0) flashTicks--;
		BEAMS.removeIf(b -> ++b.age > BEAM_LIFE);
		MARKS.removeIf(mk -> ++mk.age > MARK_LIFE);

		for (UUID id : ACTIVE) {
			PlayerEntity p = world.getPlayerByUuid(id);
			if (p != null) DemonEffects.aura(world, p, tickCount);
		}
	}

	// ---------------- HUD ----------------
	private static final String[] WORDS = {"ฆ่าอีก", "เลือด", "ฆ่า", "และฆ่าอีก"};
	private static final float[][] WORD_POS = {{0.16f, 0.28f}, {0.84f, 0.46f}, {0.20f, 0.72f}, {0.78f, 0.84f}};

	private static void renderHud(DrawContext ctx, float tickDelta) {
		MinecraftClient mc = MinecraftClient.getInstance();
		ClientPlayerEntity player = mc.player;
		if (player == null || mc.options.hudHidden || !contract) return;
		TextRenderer tr = mc.textRenderer;
		int w = ctx.getScaledWindowWidth(), h = ctx.getScaledWindowHeight();

		// กล่องมุมขวาบน: นับมอนสเตอร์ → (ครบ 66) กลายเป็นปุ่มเปิด/ปิดพลัง
		int bw = 140, bh = 36, x = w - bw - 6, y = 6;
		boolean unlocked = kills >= DemonAwakening.KILL_GOAL;
		boolean on = ACTIVE.contains(player.getUuid());
		int edgeOuter = 0xFF5A0000, edgeInner = 0xFFB00000;
		if (unlocked && on) { edgeOuter = 0xFF004A00; edgeInner = 0xFF30D030; }
		else if (unlocked) { edgeOuter = 0xFF2A2A2A; edgeInner = 0xFF808080; }
		ctx.fill(x - 2, y - 2, x + bw + 2, y + bh + 2, edgeOuter);
		ctx.fill(x - 1, y - 1, x + bw + 1, y + bh + 1, edgeInner);
		ctx.fill(x, y, x + bw, y + bh, 0xDD0C0000);
		if (!unlocked) {
			int shown = Math.min(kills, DemonAwakening.KILL_GOAL);
			ctx.drawCenteredTextWithShadow(tr, Text.literal("ฆ่าไปแล้ว: " + shown + " / " + DemonAwakening.KILL_GOAL), x + bw / 2, y + 9, 0xFFFF3030);
			int barX = x + 8, barW = bw - 16;
			ctx.fill(barX, y + bh - 12, barX + barW, y + bh - 6, 0xFF2A0000);
			ctx.fill(barX, y + bh - 12, barX + barW * shown / DemonAwakening.KILL_GOAL, y + bh - 6, 0xFFC00000);
		} else {
			ctx.drawCenteredTextWithShadow(tr, Text.literal("พลังปีศาจ: " + (on ? "เปิด" : "ปิด")), x + bw / 2, y + 8, on ? 0xFF50FF50 : 0xFFAAAAAA);
			ctx.drawCenteredTextWithShadow(tr, Text.literal("กด [" + TOGGLE_KEY.getBoundKeyLocalizedText().getString() + "] เพื่อสลับ"), x + bw / 2, y + 21, 0xFFFF6060);
		}

		if (on) {   // คำใบ้สกิลปีก
			String hint = "[" + DASH_KEY.getBoundKeyLocalizedText().getString() + "] วาป";
			ctx.drawCenteredTextWithShadow(tr, Text.literal(hint), x + bw / 2, y + bh + 8, dashCd > 0 ? 0xFF777777 : 0xFFFF6060);
		}

		// ข้อความสั่น/กระพริบรอบจอเมื่อฆ่ามอนสเตอร์
		if (flashTicks > 0) {
			float a = Math.min(1f, flashTicks / 10f);
			int alpha = (int) (a * 255);
			int red = (alpha << 24) | 0x8B0000;
			int black = (alpha << 24);
			int edge = ((int) (a * 90) << 24) | 0x8B0000;
			ctx.fill(0, 0, w, 8, edge); ctx.fill(0, h - 8, w, h, edge);
			ctx.fill(0, 0, 8, h, edge); ctx.fill(w - 8, 0, w, h, edge);

			for (int i = 0; i < WORDS.length; i++) {
				if (((flashTicks + i) / 2) % 2 != 0) continue;     // กระพริบ
				float sx = (RNG.nextFloat() - 0.5f) * 8f, sy = (RNG.nextFloat() - 0.5f) * 8f;   // สั่น
				float sc = 3.0f;
				int tw = tr.getWidth(WORDS[i]);
				ctx.getMatrices().push();
				ctx.getMatrices().translate(w * WORD_POS[i][0] + sx, h * WORD_POS[i][1] + sy, 0);
				ctx.getMatrices().scale(sc, sc, 1f);
				float ox = -tw / 2f, oy = -4f;
				for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++)
					if (dx != 0 || dy != 0) ctx.drawText(tr, WORDS[i], (int) (ox + dx), (int) (oy + dy), black, false);
				ctx.drawText(tr, WORDS[i], (int) ox, (int) oy, red, false);
				ctx.getMatrices().pop();
			}
		}
	}
}
