package net.forbric.kernel.boot;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.forbric.kernel.soak.SoakJson;
import net.forbric.kernel.util.Caught;

public final class MixedModReport {
	private MixedModReport() { }

	public record Row(String fileName, List<String> formats, String status, String detail, String bridgeId,
			long applied, long failed, String lastError) {
		Map<String, Object> toJson() {
			Map<String, Object> values = new LinkedHashMap<>();
			values.put("fileName", fileName);
			values.put("formats", formats);
			values.put("status", status);
			values.put("detail", detail);
			values.put("bridgeId", bridgeId);
			values.put("applied", applied);
			values.put("failed", failed);
			values.put("lastError", lastError);
			return values;
		}
	}

	static List<Row> snapshot(MixedModInventory inventory, MixedModSession world) {
		Map<Path, MixedModSession.Row> outcomes = new HashMap<>();
		if (world != null) for (MixedModSession.Row row : world.snapshot()) outcomes.put(row.path(), row);
		return inventory.packages().stream().map(entry -> {
			String file = entry.path().getFileName().toString();
			List<String> kinds = entry.kinds().stream().map(MixedModInventory.Kind::name).toList();
			MixedModSession.Row outcome = outcomes.get(entry.path());
			if (outcome == null) return new Row(file, kinds, entry.status().name(), entry.detail(), "", 0, 0, "");
			String status = entry.status().name();
			String detail = entry.detail();
			if (!outcome.blockedBy().isEmpty()) {
				status = "BLOCKED";
				detail = outcome.blockedBy();
			} else if (world.stopped()) {
				status = "STOPPED";
			} else if (world.running()) {
				status = outcome.failed() != 0 ? "DEGRADED" : "ACTIVE";
			}
			return new Row(file, kinds, status, detail, outcome.id(), outcome.applied(), outcome.failed(), outcome.lastError());
		}).toList();
	}

	static void write(Path report, List<Row> rows) throws IOException {
		Files.createDirectories(report.getParent());
		Path temporary = Files.createTempFile(report.getParent(), "mixed-mods-", ".tmp");
		try {
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("schema", 1);
			payload.put("packages", rows.stream().map(Row::toJson).toList());
			Files.writeString(temporary, SoakJson.encode(payload) + "\n");
			try {
				Files.move(temporary, report, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Caught.expected(e);
				Files.move(temporary, report, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}
}
