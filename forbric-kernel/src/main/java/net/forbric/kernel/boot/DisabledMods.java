/*
 * Copyright 2026 The Forbric Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.forbric.kernel.boot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.forbric.kernel.util.Caught;
import net.forbric.kernel.util.ForbricLog;

/**
 * {@code <gameDir>/forbric-disabled.txt}: packages in {@code mods/} switched off by file name.
 * {@link CrashSuspectOffer} can add a jar to the list with the player's approval.
 * Blank lines and {@code #} comments are ignored.
 *
 * <p>{@link DuplicateModArbiter} applies the jar decisions to native discovery, and
 * {@link MixedModInventory} reads all matched names before preparing world actions.
 */
public final class DisabledMods {
	/** The file name, next to {@code mods/}. */
	public static final String FILE = "forbric-disabled.txt";
	private static final Set<String> PACKAGE_EXTENSIONS = Set.of("jar", "zip", "litemod", "phar", "dll", "mini", "mworld", "mplugin");

	/** The packages this boot switched off, by file name, in the order the file lists them. */
	private static volatile List<String> switchedOff = List.of();

	private DisabledMods() {
	}

	/** What the last {@link #load} switched off, by file name; empty before it runs. */
	public static List<String> switchedOff() {
		return switchedOff;
	}

	/** Forgets the last load — for tests, and so a re-launch in one process reads the file again. */
	static void reset() {
		switchedOff = List.of();
	}

	/**
	 * Records every matching package for {@link #switchedOff} and returns the absolute paths of the jars
	 * for native discovery. Exact names win, with a case-insensitive fallback for a unique match.
	 */
	static Set<Path> load(Path rundir, Path modsDir) {
		switchedOff = List.of();
		if (rundir == null) return Set.of();
		Path file = rundir.resolve(FILE);
		if (!Files.isRegularFile(file)) return Set.of();
		List<String> names;
		try {
			names = parse(Files.readAllLines(file, StandardCharsets.UTF_8));
		} catch (Throwable t) {
			Caught.warn(t, "[Forbric/Disabled] could not read %s — nothing is switched off", FILE);
			return Set.of();
		}
		if (names.isEmpty()) return Set.of();

		List<Path> packages = List.of();
		if (modsDir != null && Files.isDirectory(modsDir)) {
			try (var entries = Files.list(modsDir)) {
				packages = entries.filter(Files::isRegularFile).sorted().toList();
			} catch (Throwable t) {
				Caught.warn(t, "[Forbric/Disabled] could not list %s — nothing is switched off", modsDir);
				return Set.of();
			}
		}
		Set<Path> disabledJars = new LinkedHashSet<>();
		Set<String> named = new LinkedHashSet<>();
		List<String> absent = new ArrayList<>();
		for (String name : names) {
			Path pkg = find(packages, name);
			if (pkg == null) {
				absent.add(name);
				continue;
			}
			String matchedName = pkg.getFileName().toString();
			named.add(matchedName);
			if (matchedName.endsWith(".jar")) disabledJars.add(pkg.toAbsolutePath());
		}
		if (!absent.isEmpty()) {
			ForbricLog.info("[Forbric/Disabled] %s lists %s, which %s not in %s — nothing to switch off there", FILE,
					String.join(", ", absent), absent.size() == 1 ? "is" : "are", modsDir);
		}
		if (!named.isEmpty()) {
			ForbricLog.info("[Forbric/Disabled] %s switches off %d package(s): %s", FILE, named.size(), String.join(", ", named));
		}
		switchedOff = List.copyOf(named);
		return Set.copyOf(disabledJars);
	}

	private static Path find(List<Path> packages, String name) {
		for (Path pkg : packages) if (pkg.getFileName().toString().equals(name)) return pkg;
		Path only = null;
		for (Path pkg : packages) {
			if (!pkg.getFileName().toString().equalsIgnoreCase(name)) continue;
			if (only != null) return null;
			only = pkg;
		}
		return only;
	}

	/** Parses unique bare package file names in the order they appear. */
	static List<String> parse(List<String> lines) {
		Set<String> names = new LinkedHashSet<>();
		int lineNo = 0;
		for (String raw : lines) {
			lineNo++;
			int hash = raw.indexOf('#');
			String line = (hash >= 0 ? raw.substring(0, hash) : raw).strip();
			if (line.isEmpty()) continue;
			int dot = line.lastIndexOf('.');
			if (line.contains("/") || line.contains("\\") || line.contains(":") || dot <= 0
					|| !PACKAGE_EXTENSIONS.contains(line.substring(dot + 1).toLowerCase(Locale.ROOT))) {
				ForbricLog.warn("[Forbric/Disabled] %s line %d: expected a package file name from the mods folder, "
						+ "e.g. some-mod-1.0.jar, got '%s' — skipped", FILE, lineNo, line);
				continue;
			}
			names.add(line);
		}
		return List.copyOf(names);
	}

	/**
	 * Appends {@code jarNames} to {@code <rundir>/forbric-disabled.txt} under {@code comment}, creating the file
	 * with a short explanation if it does not exist. Never rewrites what is already there — the file is the
	 * player's — and a name already listed is not listed twice.
	 *
	 * @param comment one line, written as a {@code #} comment above the new lines, so the player can tell later
	 *                when and why they appeared
	 */
	static void append(Path rundir, List<String> jarNames, String comment) throws IOException {
		Path file = rundir.resolve(FILE);
		List<String> existing = Files.isRegularFile(file) ? parse(Files.readAllLines(file, StandardCharsets.UTF_8)) : List.of();
		List<String> fresh = new ArrayList<>();
		for (String name : jarNames) if (!existing.contains(name) && !fresh.contains(name)) fresh.add(name);
		if (fresh.isEmpty()) return;
		StringBuilder out = new StringBuilder();
		if (!Files.exists(file)) {
			for (String line : header()) out.append(line).append('\n');
		} else {
			String text = Files.readString(file, StandardCharsets.UTF_8);
			if (!text.isEmpty() && !text.endsWith("\n")) out.append('\n');
			out.append('\n');
		}
		out.append("# ").append(comment.replace('\n', ' ').replace('\r', ' ')).append('\n');
		for (String name : fresh) out.append(name).append('\n');
		Files.writeString(file, out.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
	}

	/** The comment a new file starts with, in the system language. */
	static List<String> header() {
		if ("zh".equalsIgnoreCase(Locale.getDefault().getLanguage())) {
			return List.of(
					"# 这里列出的模组包留在 mods 文件夹里，但 Forbric 不会加载它们。",
					"# 一行写一个文件名。想重新启用哪个，就把它那一行删掉。",
					"");
		}
		return List.of(
				"# The packages listed here stay in your mods folder, but Forbric does not load them.",
				"# One file name per line. Delete a line to turn that mod back on.",
				"");
	}
}
