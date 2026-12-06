package net.forbric.kernel.runtime;

import java.util.List;
import java.util.Locale;

import net.forbric.kernel.boot.MixedModInventory;
import net.forbric.kernel.boot.MixedModReport;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

final class KernelMixedPackageScreen extends Screen {
	private static final int PAD = 8;
	private static final int LIST_TOP = 55;
	private static final int BRIGHT = 0xFFF4EFFC;
	private static final int DIM = 0xFFB8ACC9;
	private static final int ACCENT = 0xFFC8ADFF;
	private static final int WARNING = 0xFFFF9C8F;
	private final Screen parent;
	private List<MixedModReport.Row> snapshot = List.of();
	private PackageList list;
	private EditBox search;
	private int visibleCount;

	KernelMixedPackageScreen(Screen parent) {
		super(Component.literal("Mixed Packages"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		int listWidth = Math.min(280, this.width / 2);
		this.snapshot = MixedModInventory.active().reportRows();
		this.list = new PackageList(listWidth);
		this.list.setX(0);
		this.search = new EditBox(this.font, PAD, 31, Math.max(1, listWidth - PAD * 2), 18, Component.literal("Search packages"));
		this.search.setHint(Component.literal("File, format, or status"));
		this.search.setResponder(this::rebuild);
		addRenderableWidget(this.search);
		addRenderableWidget(this.list);
		addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
				.bounds(this.width / 2 - 50, this.height - 26, 100, 20).build());
		rebuild("");
	}

	@Override
	public void tick() {
		super.tick();
		var current = MixedModInventory.active().reportRows();
		if (current != snapshot && search != null) {
			snapshot = current;
			rebuild(search.getValue());
		}
	}

	private void rebuild(String query) {
		String needle = query.strip().toLowerCase(Locale.ROOT);
		var rows = snapshot.stream().filter(row -> {
			String text = row.fileName() + " " + String.join(" ", row.formats()) + " " + row.status() + " " + row.bridgeId();
			return text.toLowerCase(Locale.ROOT).contains(needle);
		}).map(PackageRow::new).toList();
		list.use(rows);
		visibleCount = rows.size();
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractBackground(graphics, mouseX, mouseY, partialTick);
		graphics.fill(0, 0, this.width, this.height, 0xEA161322);
		if (this.list != null) graphics.fill(this.list.getWidth(), 0, this.list.getWidth() + 1, this.height - 32, 0xFF4A3A65);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		if (list == null) return;
		graphics.text(this.font, this.title, PAD, 8, ACCENT);
		graphics.text(this.font, Component.literal(visibleCount + " / " + snapshot.size() + " files"), PAD, 20, DIM);
		int x = list.getWidth() + PAD;
		int y = LIST_TOP;
		int width = Math.max(1, this.width - x - PAD);
		PackageRow selected = list.getSelected();
		if (selected == null) {
			text(graphics, snapshot.isEmpty() ? "No packages in mods/" : "No matching packages", x, y, width, DIM);
			return;
		}
		MixedModReport.Row row = selected.data;
		y = text(graphics, row.fileName(), x, y, width, BRIGHT);
		y = text(graphics, row.status() + "  " + String.join(" + ", row.formats()), x, y, width, ACCENT);
		y = text(graphics, row.detail(), x, y, width, DIM);
		if (!row.bridgeId().isEmpty()) y = text(graphics, "Bridge " + row.bridgeId(), x, y, width, DIM);
		if (row.applied() + row.failed() > 0) {
			y = text(graphics, row.applied() + " applied / " + row.failed() + " failed", x, y, width, DIM);
		}
		if (!row.lastError().isEmpty()) text(graphics, row.lastError(), x, y, width, WARNING);
	}

	private int text(GuiGraphicsExtractor graphics, String value, int x, int y, int width, int colour) {
		if (value.isEmpty()) return y;
		int remaining = Math.max(0, (this.height - 32 - y) / 10);
		var lines = this.font.split(FormattedText.of(value), width);
		for (var line : lines.subList(0, Math.min(remaining, lines.size()))) {
			graphics.text(this.font, line, x, y, colour);
			y += 10;
		}
		return y + 3;
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(this.parent);
	}

	private final class PackageList extends ObjectSelectionList<PackageRow> {
		PackageList(int width) {
			super(KernelMixedPackageScreen.this.minecraft, width,
					Math.max(1, KernelMixedPackageScreen.this.height - LIST_TOP - 34), LIST_TOP, 25);
		}

		void use(List<PackageRow> rows) {
			PackageRow previous = getSelected();
			replaceEntries(rows);
			if (previous != null) {
				for (PackageRow row : rows) {
					if (row.data.fileName().equals(previous.data.fileName())) {
						setSelected(row);
						return;
					}
				}
			}
			setSelected(rows.isEmpty() ? null : rows.getFirst());
		}

		@Override
		public int getRowWidth() {
			return Math.max(1, getWidth() - PAD * 2);
		}
	}

	private final class PackageRow extends ObjectSelectionList.Entry<PackageRow> {
		private final MixedModReport.Row data;

		PackageRow(MixedModReport.Row data) {
			this.data = data;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
			graphics.text(font, font.plainSubstrByWidth(data.fileName(), getContentWidth()), getContentX(), getContentY(), BRIGHT);
			String line = data.status() + "  " + String.join(" + ", data.formats());
			graphics.text(font, font.plainSubstrByWidth(line, getContentWidth()), getContentX(), getContentY() + 11, ACCENT);
		}

		@Override
		public Component getNarration() {
			return Component.literal(data.fileName() + ", " + data.status());
		}

		@Override
		public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubled) {
			list.setSelected(this);
			return true;
		}
	}
}
