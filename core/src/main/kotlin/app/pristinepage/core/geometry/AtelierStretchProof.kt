package app.pristinepage.core.geometry

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import kotlin.math.abs
import kotlin.math.sqrt

/** Outward-rounded certificates for the continuous map defined by stored coefficients and edge weights. Rounded raster samples still need their own support validation. */
internal object AtelierStretchProof {
    private const val MAX_DEPTH = 20
    // At most two one-sided pieces per edge at a single knot. Split broad boxes rather than constructing a large cross product.
    private const val MAX_PIECE_COMBINATIONS = 16
    private val zero = Range.point(0.0)
    private val one = Range.point(1.0)
    private val three = Range.point(3.0)
    private val half = Range.point(.5)
    private val unit = Range(0.0, 1.0)

    fun certify(base: Homography, edges: List<ContourEdge>, weights: List<Pair<Double, Double>>,
        budget: GeometryProofBudget = GeometryProofBudget(), checkpoint: () -> Unit) {
        val source = base.sourceSize
        val dx = Range.point((base.outputSize.width - 1).toDouble())
        val dy = Range.point((base.outputSize.height - 1).toDouble())
        val sx = Range.point((source.width - 1).toDouble())
        val sy = Range.point((source.height - 1).toDouble())
        val raw = base.backwardCoefficients().map(Range::point)
        val sign = if (raw[8].lo > 0) one else Range.point(-1.0)
        val a = raw[0] * dx / sx * sign; val b = raw[1] * dy / sx * sign; val c = raw[2] / sx * sign
        val d = raw[3] * dx / sy * sign; val e = raw[4] * dy / sy * sign; val f = raw[5] / sy * sign
        val g = raw[6] * dx * sign; val k = raw[7] * dy * sign; val z = raw[8] * sign
        val corners = listOf(z, z + g, z + g + k, z + k)
        val w = Range(corners.minOf { it.lo }, corners.maxOf { it.hi })
        if (w.lo <= 0.0) invalid("Uncertain cubic base denominator")
        val det = a * (e * z - f * k) - b * (d * z - f * g) + c * (d * k - e * g)
        val w2 = w * w
        val j = det / (w2 * w)
        if (j.lo <= 0.0) invalid("Uncertain cubic base determinant")
        val uv = Components(a * k - b * g, d * k - e * g)
        val vu = Components(b * g - a * k, e * g - d * k)
        val uConstant = Components(a * z - c * g, d * z - f * g)
        val vConstant = Components(b * z - c * k, e * z - f * k)
        val (xu, yu) = (uv * unit + uConstant) / w2
        val (xv, yv) = (vu * unit + vConstant) / w2
        val norm = upperNorm(xu.magnitude, yu.magnitude, xv.magnitude, yv.magnitude)
        val baseSigma = Range.point(j.lo) / Range.point(norm)
        // The global lower chord bound includes the ratio of endpoint denominators. A local Jacobian bound alone would not prove global injectivity.
        val chord = baseSigma * (Range.point(w.lo) / Range.point(w.hi))
        val (top, right, bottom, left) = edges.mapIndexed { index, edge -> bound(edge, weights[index], source) }
        val cu = Range.point(maxOf(top.speed, bottom.speed)) + Range.point(left.amplitude) + Range.point(right.amplitude)
        val cv = Range.point(maxOf(left.speed, right.speed)) + Range.point(top.amplitude) + Range.point(bottom.amplitude)
        val correction = Range.point(upperNorm(cu.hi, cv.hi))
        val sigma = if (correction.hi < (chord * Range.point(.5)).lo) (baseSigma - correction).lo
        else {
            // A large shear is not necessarily a fold. Prove strong monotonicity of the exact map by bounding the symmetric part of its Jacobian everywhere, including either side of each knot.
            val xx = xu + top.dx.hull(bottom.dx) + right.x - left.x
            val yx = yu + top.dy.hull(bottom.dy) + right.y - left.y
            val xy = xv + left.dx.hull(right.dx) + bottom.x - top.x
            val yy = yv + left.dy.hull(right.dy) + bottom.y - top.y
            val off = Range.point(((xy + yx) * Range.point(.5)).magnitude)
            val aMin = Range.point(xx.lo)
            val bMin = Range.point(yy.lo)
            val minimumDet = aMin * bMin - off * off
            // The matrix with the lower diagonal entries and worst off-diagonal magnitude bounds the quadratic form (using absolute input components). Its smaller eigenvalue is at least det/trace.
            if (xx.lo > 0.0 && yy.lo > 0.0 && minimumDet.lo > 0.0) (minimumDet / (aMin + bMin)).lo else 0.0
        }
        val maximumNorm = Range.point(norm) + correction
        val minimumJ = (Range.point(sigma) * Range.point(sigma)).lo
        // Every Jacobian, including the median, is at most M²/2. This stricter global check avoids treating a sample as a proof.
        val maximumJ = maximumNorm * maximumNorm * Range.point(.5)
        val global = sigma >= 1e-4 && maximumNorm.hi <= 100.0 &&
            minimumJ > relativeFloor(maximumJ.hi) && (maximumNorm / Range.point(sigma)).hi <= 1000.0
        if (!global) {
            val departures = edges.mapIndexed { index, edge -> Departure(edge, weights[index], source) }
            certifyBySubdivision(departures, budget, checkpoint) { u, v ->
                // Intersect two enclosures of the same affine denominator, preserving its certified sign even on a coarse box.
                val denominator = (z + g * u + k * v).intersection(w)
                    ?: invalid("Inconsistent cubic base denominator")
                val squared = denominator * denominator
                (uv * v + uConstant) / squared to (vu * u + vConstant) / squared
            }
        }

        // Injectivity and continuity send interior points to interior points. Each coordinate reaches its extrema on the actual four boundaries.
        val cornerX = listOf(c, a + c, a + b + c, b + c).mapIndexed { i, x -> x / corners[i] * sx }
        val cornerY = listOf(f, d + f, d + e + f, e + f).mapIndexed { i, y -> y / corners[i] * sy }
        val endpoints = listOf(0 to 1, 1 to 2, 3 to 2, 0 to 3)
        edges.forEachIndexed { i, edge ->
            val (start, end) = endpoints[i]
            extent(edge, weights[i], corners[start], corners[end], cornerX[start], cornerX[end], sx.lo, PointPx::x, budget, checkpoint)
            extent(edge, weights[i], corners[start], corners[end], cornerY[start], cornerY[end], sy.lo, PointPx::y, budget, checkpoint)
        }
    }

    private fun relativeFloor(maximumJ: Double) = maxOf(1e-10, (Range.point(maximumJ) * Range.point(1e-4)).hi)

    /**
     * Positive du.x, dv.y and determinant on the whole square imply global injectivity for this continuous piecewise-smooth map. At any fixed source x, solve monotonically for u(v), clamping to u=0 or 1 when that x is absent. The path is Lipschitz since du.x has a uniform positive lower bound. Along it y increases: its derivative is det/du.x when solving in a smooth interior, and dv.y when clamped or when the path stays on a vertical knot (u'=0 almost everywhere there). Horizontal knot levels are finite. The same argument applies to the closed boundary, so self-intersections cannot pass.
     */
    private fun certifyBySubdivision(edges: List<Departure>, budget: GeometryProofBudget, checkpoint: () -> Unit,
        baseDerivatives: (u: Range, v: Range) -> Pair<Components, Components>) {
        var minimumJ = Double.POSITIVE_INFINITY
        var maximumJ = 0.0

        fun visit(u: Range, v: Range, depth: Int) {
            checkpoint()
            budget.processed()
            val (baseU, baseV) = baseDerivatives(u, v)
            val top = edges[0].over(u)
            val right = edges[1].over(v)
            val bottom = edges[2].over(u)
            val left = edges[3].over(v)
            val j = certifyBox(u, v, baseU, baseV, top, right, bottom, left)
            if (j != null) {
                minimumJ = minOf(minimumJ, j.lo)
                maximumJ = maxOf(maximumJ, j.hi)
                return
            }
            if (depth == MAX_DEPTH) invalid("Unresolved cubic deformation or stretch")
            budget.schedule(2)
            if (u.hi - u.lo >= v.hi - v.lo) {
                val mid = (u.lo + u.hi) * .5
                visit(Range(u.lo, mid), v, depth + 1)
                visit(Range(mid, u.hi), v, depth + 1)
            } else {
                val mid = (v.lo + v.hi) * .5
                visit(u, Range(v.lo, mid), depth + 1)
                visit(u, Range(mid, v.hi), depth + 1)
            }
        }

        budget.schedule(1)
        visit(unit, unit, 0)
        // A certified upper bound on the entire determinant is also an upper bound on its reference median.
        if (minimumJ <= relativeFloor(maximumJ)) invalid("Cubic relative determinant exceeds the active-source limits")
    }

    private fun certifyBox(u: Range, v: Range, baseU: Components, baseV: Components,
        top: List<DepartureBounds>, right: List<DepartureBounds>, bottom: List<DepartureBounds>,
        left: List<DepartureBounds>): Range? {
        val combinations = top.size * right.size * bottom.size * left.size
        if (combinations > MAX_PIECE_COMBINATIONS) return null
        fun values(pieces: List<DepartureBounds>) = pieces.map(DepartureBounds::value).reduce(Components::hull)
        val uOffset = baseU + values(right) - values(left)
        val vOffset = baseV + values(bottom) - values(top)
        val uColumns = top.flatMap { t -> bottom.map { b -> uOffset + t.slope.mix(b.slope, v) } }
        val vColumns = left.flatMap { l -> right.map { r -> vOffset + l.slope.mix(r.slope, u) } }
        var result: Range? = null
        // Keep both components of each one-sided tangent together through the determinant. Only hull scalar bounds after all piece combinations pass.
        for (du in uColumns) for (dv in vColumns) {
            val j = du.x * dv.y - du.y * dv.x
            // A single enclosure covers every derivative in this box. A multi-piece combination may not actually coexist; it can only block admission, not witness a fold by itself.
            if (combinations == 1 && j.hi <= 0.0) invalid("Cubic deformation folds")
            if (du.x.lo <= 0.0 || dv.y.lo <= 0.0 || j.lo <= 1e-10) return null
            val norm = Range.point(upperNorm(du.x.magnitude, du.y.magnitude, dv.x.magnitude, dv.y.magnitude))
            val lowerJ = Range.point(j.lo)
            if (norm.hi > 100.0 || (lowerJ / norm).lo < 1e-4 || (norm * norm / lowerJ).hi > 1000.0) return null
            val bound = Range(j.lo, minOf(j.hi, (norm * norm * half).hi))
            result = result?.hull(bound) ?: bound
        }
        return result
    }

    private fun extent(edge: ContourEdge, weights: Pair<Double, Double>, a: Range, b: Range,
        start: Range, end: Range, limit: Double, axis: (PointPx) -> Double,
        budget: GeometryProofBudget, checkpoint: () -> Unit) {
        val permitted = Range(-.25, limit + .25)
        if (edge.chordOnly) {
            if (!permitted.contains(start.hull(end))) invalid("Cubic extent exceeds the quarter-pixel visibility limit")
            return
        }
        val residualA = start - Range.point(axis(edge.at(0.0)))
        val residualB = end - Range.point(axis(edge.at(1.0)))
        val storedA = Range.point(abs(weights.first))
        val storedB = Range.point(abs(weights.second))
        // Difference of the two chord fractions: s(1−s)(b·storedA − storedB·a)/(denominator·storedDenominator).
        val minDenominator = Range.point(minOf(a.lo, b.lo)) * Range.point(minOf(storedA.lo, storedB.lo))
        val delta = (Range.point((b * storedA - storedB * a).magnitude) * Range.point(.25) / minDenominator).hi
        val pad = (Range.point(delta) * Range.point((end - start).magnitude)).hi
        val residual = Range(minOf(residualA.lo, residualB.lo), maxOf(residualA.hi, residualB.hi)) + Range(-pad, pad)
        for ((_, _, cubic) in edge.segments) {
            val controls = listOf(cubic.start, cubic.outgoing, cubic.incoming, cubic.end).map { Range.point(axis(it)) }
            if (permitted.contains(controls.reduce(Range::hull) + residual)) continue
            budget.schedule(1)
            certifyExtent(controls, residual, permitted, budget, checkpoint, 0)
        }
    }

    private fun certifyExtent(controls: List<Range>, residual: Range, permitted: Range,
        budget: GeometryProofBudget, checkpoint: () -> Unit, depth: Int) {
        checkpoint()
        budget.processed()
        if (permitted.contains(controls.reduce(Range::hull) + residual)) return
        // An endpoint wholly outside is a real trace witness. Off-image interior controls alone are not.
        if (depth == MAX_DEPTH || permitted.intersection(controls.first() + residual) == null ||
            permitted.intersection(controls.last() + residual) == null) {
            invalid("Cubic extent exceeds or cannot certify the quarter-pixel visibility limit")
        }
        budget.schedule(2)
        val (a, b, c, d) = controls
        val ab = (a + b) * half
        val bc = (b + c) * half
        val cd = (c + d) * half
        val abc = (ab + bc) * half
        val bcd = (bc + cd) * half
        val middle = (abc + bcd) * half
        certifyExtent(listOf(a, ab, abc, middle), residual, permitted, budget, checkpoint, depth + 1)
        certifyExtent(listOf(middle, bcd, cd, d), residual, permitted, budget, checkpoint, depth + 1)
    }

    private data class EdgeBound(val amplitude: Double, val speed: Double, val x: Range, val y: Range, val dx: Range, val dy: Range)

    private data class Components(val x: Range, val y: Range) {
        operator fun plus(other: Components) = Components(x + other.x, y + other.y)
        operator fun minus(other: Components) = Components(x - other.x, y - other.y)
        operator fun times(t: Range) = Components(x * t, y * t)
        operator fun div(t: Range) = Components(x / t, y / t)
        fun hull(other: Components) = Components(x.hull(other.x), y.hull(other.y))

        // Each component is affine in the blend parameter for any fixed endpoint values. Bound it at both parameter ends.
        fun mix(other: Components, t: Range): Components {
            fun at(s: Range) = this * (one - s) + other * s
            return at(Range.point(t.lo)).hull(at(Range.point(t.hi)))
        }
    }

    private data class DepartureBounds(val value: Components, val slope: Components)

    private class Departure(edge: ContourEdge, weights: Pair<Double, Double>, source: PixelSize) {
        private val a = Range.point(abs(weights.first))
        private val b = Range.point(abs(weights.second))
        private val pieces = if (edge.chordOnly) emptyList() else edge.segments.map { piece ->
            DeparturePiece(piece, departureControls(piece, edge, source))
        }

        fun over(s: Range): List<DepartureBounds> {
            if (pieces.isEmpty()) return listOf(DepartureBounds(Components(zero, zero), Components(zero, zero)))
            fun denominator(p: Range) = (one - p) * a + p * b
            val lo = Range.point(s.lo)
            val hi = Range.point(s.hi)
            val loDenominator = denominator(lo)
            val hiDenominator = denominator(hi)
            // t(s) is increasing, and its denominator is affine. Enclose the two endpoints separately to retain both facts.
            val t = Range((lo * b / loDenominator).lo, (hi * b / hiDenominator).hi)
            val w = loDenominator.hull(hiDenominator)
            val chainRule = a * b / (w * w)
            val bounds = pieces.mapNotNull { piece ->
                // Closed intersections deliberately include BOTH one-sided derivatives at shared knots.
                val overlap = t.intersection(Range(piece.segment.start, piece.segment.end)) ?: return@mapNotNull null
                piece.over(overlap, chainRule)
            }
            if (bounds.isEmpty()) invalid("Uncertain cubic edge partition")
            return bounds
        }
    }

    private class DeparturePiece(val segment: ContourSegment, private val controls: List<Components>) {
        private val start = Range.point(segment.start)
        private val width = Range.point(segment.end) - start
        private val derivative = (1..3).map { i -> (controls[i] - controls[i - 1]) * three / width }

        fun over(t: Range, chainRule: Range): DepartureBounds {
            val local = ((t - start) / width).intersection(unit) ?: invalid("Uncertain cubic segment domain")
            val ab = controls[0].mix(controls[1], local)
            val bc = controls[1].mix(controls[2], local)
            val cd = controls[2].mix(controls[3], local)
            val value = ab.mix(bc, local).mix(bc.mix(cd, local), local)
            val slope = derivative[0].mix(derivative[1], local).mix(derivative[1].mix(derivative[2], local), local)
            return DepartureBounds(value, slope * chainRule)
        }
    }

    private fun departureControls(piece: ContourSegment, edge: ContourEdge, source: PixelSize): List<Components> {
        val low = Range.point(piece.start)
        val high = Range.point(piece.end)
        val width = high - low
        val sites = listOf(low, low + width / three, high - width / three, high)
        val cubic = piece.cubic
        val start = edge.at(0.0)
        val end = edge.at(1.0)
        val sx = Range.point((source.width - 1).toDouble())
        val sy = Range.point((source.height - 1).toDouble())
        return listOf(cubic.start, cubic.outgoing, cubic.incoming, cubic.end).zip(sites) { p, t ->
            Components(component(p, start, end, t, sx, PointPx::x), component(p, start, end, t, sy, PointPx::y))
        }
    }

    private fun bound(edge: ContourEdge, weights: Pair<Double, Double>, source: PixelSize): EdgeBound {
        if (edge.chordOnly) return EdgeBound(0.0, 0.0, zero, zero, zero, zero)
        var amp = 0.0
        var velocity = 0.0
        var x = zero
        var y = zero
        var dx = zero
        var dy = zero
        for (piece in edge.segments) {
            val width = Range.point(piece.end) - Range.point(piece.start)
            val controls = departureControls(piece, edge, source).map { it.x to it.y }
            amp = maxOf(amp, controls.maxOf { (x, y) -> upperNorm(x.magnitude, y.magnitude) })
            val derivative = (1..3).map { i ->
                (controls[i].first - controls[i - 1].first) * three / width to
                    (controls[i].second - controls[i - 1].second) * three / width
            }
            for ((cx, cy) in controls) { x = x.hull(cx); y = y.hull(cy) }
            for ((cx, cy) in derivative) { dx = dx.hull(cx); dy = dy.hull(cy) }
            velocity = maxOf(velocity, derivativeBound(derivative[0], derivative[1], derivative[2], 3))
        }
        // The exact evaluator model uses the stored binary64 endpoint weights as constants.
        val a = abs(weights.first)
        val b = abs(weights.second)
        val ratio = Range.point(maxOf(a, b)) / Range.point(minOf(a, b))
        val reparameterization = Range((one / ratio).lo, ratio.hi)
        return EdgeBound(amp, (Range.point(velocity) * ratio).hi, x, y, dx * reparameterization, dy * reparameterization)
    }

    /** An outward-rounded De Casteljau split tightens the quadratic derivative hull without relaxing the fold limit. */
    private fun derivativeBound(a: Pair<Range, Range>, b: Pair<Range, Range>, c: Pair<Range, Range>, depth: Int): Double {
        if (depth == 0) return listOf(a, b, c).maxOf { (x, y) -> upperNorm(x.magnitude, y.magnitude) }
        fun middle(p: Pair<Range, Range>, q: Pair<Range, Range>) =
            (p.first + q.first) * half to (p.second + q.second) * half
        val ab = middle(a, b)
        val bc = middle(b, c)
        val center = middle(ab, bc)
        return maxOf(derivativeBound(a, ab, center, depth - 1), derivativeBound(center, bc, c, depth - 1))
    }

    private fun component(p: PointPx, start: PointPx, end: PointPx, t: Range, size: Range, coordinate: (PointPx) -> Double): Range {
        val a = Range.point(coordinate(start))
        val b = Range.point(coordinate(end))
        return (Range.point(coordinate(p)) - (a + (b - a) * t)) / size
    }

    private fun upperNorm(vararg values: Double): Double {
        val squared = values.fold(zero) { sum, value ->
            val range = Range.point(value)
            sum + range * range
        }
        return Math.nextUp(sqrt(squared.hi))
    }

    private fun invalid(message: String): Nothing = throw InvalidInverseMapException(message)

    /** Each endpoint encloses one rounded binary64 operation. No FMA, and no assuming a positive divisor after rounding toward zero. */
    private data class Range(val lo: Double, val hi: Double) {
        init { if (!lo.isFinite() || !hi.isFinite() || lo > hi) invalid("Uncertain cubic interval") }
        val magnitude get() = maxOf(abs(lo), abs(hi))
        fun hull(r: Range) = Range(minOf(lo, r.lo), maxOf(hi, r.hi))
        fun contains(r: Range) = lo <= r.lo && hi >= r.hi
        fun intersection(r: Range): Range? {
            val lower = maxOf(lo, r.lo)
            val upper = minOf(hi, r.hi)
            return if (lower <= upper) Range(lower, upper) else null
        }
        operator fun plus(r: Range) = Range(Math.nextDown(lo + r.lo), Math.nextUp(hi + r.hi))
        operator fun minus(r: Range) = Range(Math.nextDown(lo - r.hi), Math.nextUp(hi - r.lo))
        operator fun times(r: Range): Range {
            val a = lo * r.lo; val b = lo * r.hi; val c = hi * r.lo; val d = hi * r.hi
            return Range(Math.nextDown(minOf(a, b, c, d)), Math.nextUp(maxOf(a, b, c, d)))
        }
        operator fun div(r: Range): Range {
            if (r.lo <= 0.0) invalid("Uncertain positive cubic divisor")
            return this * Range(Math.nextDown(1.0 / r.hi), Math.nextUp(1.0 / r.lo))
        }
        companion object { fun point(x: Double) = Range(x, x) }
    }
}
