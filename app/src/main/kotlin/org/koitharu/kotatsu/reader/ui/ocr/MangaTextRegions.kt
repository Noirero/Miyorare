package org.koitharu.kotatsu.reader.ui.ocr

// All coordinates are in sampled page pixels, with exclusive right/bottom edges.
private class Region(
	val l: Int, val t: Int, val r: Int, val b: Int, val pixels: Int, val parts: Int = 1,
	val minInk: Int = pixels, val maxInk: Int = pixels,
) {
	val width get() = r - l
	val height get() = b - t

	fun union(other: Region) = Region(minOf(l, other.l), minOf(t, other.t), maxOf(r, other.r),
		maxOf(b, other.b), pixels + other.pixels, parts + other.parts,
		minOf(minInk, other.minInk), maxOf(maxInk, other.maxInk))
}

private class Interior(val bounds: Region) {
	val lines = mutableListOf<Region>()

	fun add(glyph: Region, w: Int, vertical: Boolean) {
		if (glyph.l <= bounds.l || glyph.t <= bounds.t || glyph.r >= bounds.r || glyph.b >= bounds.b) return
		var group = glyph
		for (i in lines.indices.reversed()) {
			val line = lines[i]
			val dx = if (vertical) w / 60 else w / 24
			val dy = if (vertical) w / 24 else w / 60
			if (maxOf(group.l, line.l) - minOf(group.r, line.r) >= dx ||
				maxOf(group.t, line.t) - minOf(group.b, line.b) >= dy) continue
			group = group.union(lines.removeAt(i))
		}
		check(lines.size < 256)
		lines.add(group)
	}

	fun collect(output: MutableList<Block>, vertical: Boolean, w: Int, h: Int) {
		// Merge consecutive, similarly sized lines in a single balloon. Keep small ruby text separate.
		val groups = mutableListOf<Region>()
		for (line in lines.sortedBy { if (vertical) -it.r else it.t }) {
			// Regular hatch marks and seams repeat nearly identical amounts of ink.
			if (line.parts >= 4 && line.minInk * 5 >= line.maxInk * 4) continue
			if (line.parts < 2 || maxOf(line.width, line.height) < 16 ||
				line.pixels * 20 < line.width * line.height || line.pixels * 4 > line.width * line.height * 3) continue
			val previous = groups.lastOrNull()
			if (!vertical && previous != null && line.t - previous.b in 0..line.height &&
				previous.height >= line.height * 2 / 3 &&
				minOf(previous.r, line.r) - maxOf(previous.l, line.l) >= minOf(previous.width, line.width) / 2) {
				groups[groups.lastIndex] = previous.union(line)
			} else {
				groups.add(line)
			}
		}
		for (box in groups) {
			if (box.width * box.height > w * h / 8 || box.width > w * 2 / 3) continue
			check(output.size < 64)
			output.add(Block(maxOf(bounds.l, box.l - 6), maxOf(bounds.t, box.t - 6),
				minOf(bounds.r, box.r + 6), minOf(bounds.b, box.b + 6), ""))
		}
	}
}

/** Label enclosed backgrounds first. Ink can only join ink in the same balloon or caption. */
internal fun textRegions(gray: ByteArray, w: Int, h: Int, vertical: Boolean): List<Block> {
	require(w in 1..2049 && h in 1..2049 && gray.size == w * h)
	val labels = ShortArray(gray.size)
	val queue = IntArray(gray.size)
	val interiors = mutableListOf<Interior>()
	fun dark(i: Int) = (gray[i].toInt() and 255) < 145
	for (start in gray.indices) {
		if (labels[start].toInt() != 0) continue
		// The topmost pixel's upper neighbour was already visited in scan order.
		val parent = if (start >= w) labels[start - w].toInt() else -1
		val ink = dark(start)
		var l = start % w
		var r = l
		val t = start / w
		var b = t
		var count = 0
		fun visit(i: Int) {
			if (labels[i].toInt() == 0 && dark(i) == ink) {
				labels[i] = -1
				queue[count++] = i
			}
		}
		visit(start)
		var cursor = 0
		while (cursor < count) {
			val i = queue[cursor++]
			val x = i % w
			l = minOf(l, x)
			r = maxOf(r, x)
			b = maxOf(b, i / w)
			if (x > 0) visit(i - 1)
			if (x < w - 1) visit(i + 1)
			if (i >= w) visit(i - w)
			if (i < gray.size - w) visit(i + w)
		}
		if (count < 8) continue
		val component = Region(l, t, r + 1, b + 1, count)
		if (ink && parent > 0 && maxOf(r - l, b - t) <= w / 10) {
			interiors[parent - 1].add(component, w, vertical)
		}
		if (!ink && l > 0 && t > 0 && r < w - 1 && b < h - 1 &&
			component.width in w / 20..w * 3 / 4 && component.height in h / 32..h * 3 / 4 &&
			count * 2 >= component.width * component.height) {
			check(interiors.size < 512)
			interiors.add(Interior(component))
			for (i in 0 until count) labels[queue[i]] = interiors.size.toShort()
		}
	}
	return buildList { interiors.forEach { it.collect(this, vertical, w, h) } }
}
