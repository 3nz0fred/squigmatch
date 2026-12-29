"""Parametric-EQ fitting.

Strategy (replaces the old 72-trajectory threaded multi-start):
  1. The overall level difference is solved in closed form on every evaluation
     (volume is free, so no band is ever spent on a broadband offset).
  2. Bands are added one at a time where the smoothed residual has the largest
     weighted area, and all bands are re-polished jointly with L-BFGS-B.
     This yields an RMSE-vs-band-count curve for free.
  3. Gradients are exact: complex-step derivatives of the RBJ coefficients plus
     d(dB)/d(theta) = (20/ln10) * Re(N'/N - D'/D).
  4. The treble is trusted less: weights roll off above ~8 kHz and boosts above
     10 kHz are softly capped relative to the EQ's own mid-band level.
"""
from __future__ import annotations

import math
import time
from dataclasses import dataclass, field, replace

import numpy as np
from scipy.optimize import minimize

from . import dsp
from .dsp import FREQ_GRID, GRID_OCT_STEP, PEQFilter

SHELF_Q = (0.4, 1.5)         # outside this an RBJ shelf over/undershoots audibly
SHELF_Q_START = 0.707
PLACEBO_BANDS = 30           # beyond this you are fitting measurement noise (the UI says so, cheerfully)
FULL_POLISH_MAX_BANDS = 24   # above this, new bands are polished locally (see fit())
REFRESH_EVERY = 10           # ...with a full re-polish every this many added bands
LOCAL_NEIGHBOURS = 12        # bands (nearest in frequency, within LOCAL_OCTAVES) re-polished with a new one
LOCAL_OCTAVES = 1.0
_STEP = 1e-30  # complex-step size
# Leading axis selects log frequency, gain or log Q. Broadcast across bands.
_PERTURBATIONS = 1j * _STEP * np.eye(3)[:, None, :]


def _coefficient_derivatives(p, codes, fs):
    """Return real derivatives in (coefficient, parameter, band) order."""
    pc = p + _PERTURBATIONS
    coeffs = dsp.biquad_coeffs(10 ** pc[:, :, 0], pc[:, :, 1], 10 ** pc[:, :, 2], codes, fs)
    return np.asarray(coeffs).imag / _STEP


class StopRequested(Exception):
    pass


class _Stopped(Exception):
    """Internal: carries the best parameters found when a stop was requested."""

    def __init__(self, x):
        super().__init__("stopped")
        self.x = x


@dataclass
class OptimizerConfig:
    n_bands: int = 10
    min_freq: float = 20.0
    max_freq: float = 16000.0
    max_boost_db: float = 12.0
    max_cut_db: float = -18.0
    min_q: float = 0.35
    max_q: float = 10.0
    use_shelves: bool = True
    treble_rolloff_hz: float = 8000.0     # weights fall as (f0/f)^2 above this
    treble_cap_from_hz: float = 10000.0   # boosts above this frequency...
    treble_boost_cap_db: float = 6.0      # ...are softly limited to this many dB over the EQ's mid level
    smoothing: bool = True                # fit a smoothed difference (smooth_oct, widening to treble_smooth_oct)
    smooth_oct: float = 1 / 24
    treble_smooth_oct: float = 1 / 3
    refine_rounds: int = 6                # after all bands are placed, try moving the weakest band this many times
    gain_penalty: float = 2e-4            # discourages oversized / cancelling bands
    q_soft_max: float = 6.0               # Q above this costs a little extra
    q_penalty: float = 0.05
    cap_penalty: float = 0.5
    level_penalty: float = 0.005          # nudges the EQ towards 0 dB in the mids (300 Hz - 3 kHz); kept small
                                          # because it biases fits whose real difference sits in the mids
    fs: float = dsp.FS_DEFAULT
    polish_iters: int = 60
    final_iters: int = 400
    # A device whose shelves have their own limits (set by DeviceProfile.apply): (lo, hi), or None = like a peak.
    shelf_gain_limit: tuple | None = None
    shelf_q_limit: tuple | None = None


@dataclass
class OptimizeResult:
    filters: list
    eq_db: np.ndarray
    level_offset_db: float
    rmse_db: float                 # trust-weighted, level-matched (what the optimizer minimises)
    rmse_unweighted_db: float = 0.0  # plain level-matched RMSE over the passband
    weights: np.ndarray | None = None
    history: list = field(default_factory=list)  # [(n_bands, rmse_db)]
    requested_bands: int = 0
    dropped_bands: int = 0         # fitted bands under MIN_AUDIBLE_GAIN_DB, removed from the result
    stopped: bool = False
    seconds: float = 0.0
    evaluations: int = 0


def passband_mask(cfg: OptimizerConfig, valid=None) -> np.ndarray:
    m = (FREQ_GRID >= cfg.min_freq) & (FREQ_GRID <= cfg.max_freq)
    return m & valid if valid is not None else m


def default_weights(cfg: OptimizerConfig, valid=None) -> np.ndarray:
    w = np.ones_like(FREQ_GRID)
    w[(FREQ_GRID < cfg.min_freq) | (FREQ_GRID > cfg.max_freq)] = 0.02
    hi = FREQ_GRID > cfg.treble_rolloff_hz
    w[hi] *= (cfg.treble_rolloff_hz / FREQ_GRID[hi]) ** 2
    if valid is not None:
        w[~valid] = 0.0
    return w


def _q_range(cfg: OptimizerConfig):
    """The Q limits of the config (a device's or the user's), as a valid (lo, hi) pair."""
    lo, hi = float(cfg.min_q), float(cfg.max_q)
    return (lo, max(lo, hi))


def shelf_q_range(cfg: OptimizerConfig):
    """Shelf Q: the well-behaved range (SHELF_Q) inside what the config and the device allow. A device limit is
    never exceeded: when it doesn't reach SHELF_Q at all, its value nearest to SHELF_Q_START is used."""
    q_lo, q_hi = _q_range(cfg)
    if cfg.shelf_q_limit is not None:
        q_lo, q_hi = max(q_lo, cfg.shelf_q_limit[0]), min(q_hi, cfg.shelf_q_limit[1])
        if q_lo > q_hi:
            q_lo = q_hi = min(max(cfg.shelf_q_limit[0], 1e-3), cfg.shelf_q_limit[1])
            return q_lo, q_hi
    lo, hi = max(SHELF_Q[0], q_lo), min(SHELF_Q[1], q_hi)
    if lo > hi:  # the device can't do a well-behaved shelf: use its limit nearest to one
        lo = hi = min(max(SHELF_Q_START, q_lo), q_hi)
    return lo, hi


MAX_OUT_GAIN_DB = 30.0
MAX_OUT_Q = 30.0
# Max out fits up to here, not 20 kHz. Above ~16 kHz an IEM measurement is mostly the coupler (deep, sharp
# resonances that differ between rigs and fits) and is barely audible; trusted equally, it drew 1-4 of a 10-band
# device's filters to ±12 dB swings near 19.6 kHz (seen on a SnowSky Melody). On 12 random same-rig IEM pairs,
# fitting to 16 kHz used no bands above it (vs 15) and matched 20 Hz - 12 kHz better (0.29 vs 0.35 dB rms).
MAX_OUT_MAX_FREQ_HZ = 16000.0


def max_out(cfg: OptimizerConfig) -> OptimizerConfig:
    """The most aggressive fit: 20 Hz - 16 kHz (see MAX_OUT_MAX_FREQ_HZ), the widest gain and Q, every frequency
    in that range trusted equally, almost no smoothing and no soft limits. A device profile still clamps it."""
    return replace(cfg, min_freq=20.0, max_freq=MAX_OUT_MAX_FREQ_HZ, max_boost_db=MAX_OUT_GAIN_DB, max_cut_db=-MAX_OUT_GAIN_DB,
                   min_q=0.1, max_q=MAX_OUT_Q, treble_rolloff_hz=20000.0, treble_boost_cap_db=MAX_OUT_GAIN_DB,
                   gain_penalty=1e-5, q_soft_max=MAX_OUT_Q, level_penalty=0.0, smooth_oct=1 / 48,
                   treble_smooth_oct=1 / 12, refine_rounds=max(cfg.refine_rounds, 12),
                   final_iters=max(cfg.final_iters, 800))


def _bounds_for(code: int, cfg: OptimizerConfig):
    gain = (cfg.max_cut_db, cfg.max_boost_db)
    if code in (1, 2):
        if cfg.shelf_gain_limit is not None:
            gain = (max(gain[0], cfg.shelf_gain_limit[0]), min(gain[1], cfg.shelf_gain_limit[1]))
        q_lo, q_hi = shelf_q_range(cfg)
        q = (math.log10(q_lo), math.log10(q_hi))
        if code == 1:
            lo = max(20.0, cfg.min_freq)
            hi = max(lo * 1.5, min(400.0, cfg.max_freq / 2))
        else:
            hi = min(16000.0, cfg.max_freq)
            lo = min(max(2000.0, cfg.min_freq * 2), hi / 1.5)
        return [(math.log10(lo), math.log10(hi)), gain, q]
    q_lo, q_hi = _q_range(cfg)
    return [(math.log10(cfg.min_freq), math.log10(max(cfg.max_freq, cfg.min_freq))), gain,
            (math.log10(q_lo), math.log10(q_hi))]


_ABS2_FLOOR = 1e-300  # same floor as dsp.cascade_db, so log() can never see 0


class _Problem:
    """Loss + exact gradient for a fixed set of filter types."""

    def __init__(self, delta, weights, codes, cfg: OptimizerConfig, should_stop=None, base_eq=None):
        self.delta = np.asarray(delta, dtype=np.float64)
        # response of bands that are frozen during this solve (local polishing / trial insertion)
        self.base_eq = np.zeros_like(self.delta) if base_eq is None else np.asarray(base_eq, dtype=np.float64)
        self.w = np.asarray(weights, dtype=np.float64)
        self.wsum = max(float(self.w.sum()), 1e-12)
        # Own the codes so caller mutations cannot invalidate the cached decision.
        self.codes = np.array(codes, dtype=np.int32, copy=True)
        self.codes.setflags(write=False)
        # A single peak code broadcasts over every band. Decide once per
        # problem, including local fits whose frozen shelves are in base_eq.
        self._coeff_codes = self.codes
        if self.codes.size > 1 and (self.codes == dsp.TYPE_CODE["PK"]).all():
            self._coeff_codes = self.codes[:1]
        self.cfg = cfg
        z1, z2 = dsp.z_terms(FREQ_GRID, cfg.fs)
        self._basis = np.array([np.ones_like(z1), z1, z2]).view(np.float64)
        self.mid = slice(FREQ_GRID.searchsorted(300.0), FREQ_GRID.searchsorted(3000.0, side="right"))
        self.cap = slice(FREQ_GRID.searchsorted(cfg.treble_cap_from_hz), None)
        self.n_cap = max(FREQ_GRID.size - int(self.cap.start), 1)
        self.log_q_soft = math.log10(cfg.q_soft_max)
        self.should_stop = should_stop
        self.evals = 0
        self.best_loss, self.best_x = math.inf, None

    def _forward(self, coeffs):
        """Return complex numerator, denominator and per-band response in dB."""
        k = len(coeffs[0])
        # Pair numerator and denominator by polynomial term, then evaluate both
        # over the same interleaved real/imaginary frequency basis.
        b0, b1, b2, a0, a1, a2 = coeffs
        terms = np.array([b0, a0, b1, a1, b2, a2]).reshape(3, 2 * k)
        values = np.einsum("tb,tf->bf", terms, self._basis)
        nd = values.view(np.complex128).reshape(2, k, FREQ_GRID.size)
        power = np.square(nd.real)
        power += np.square(nd.imag)
        np.maximum(power, _ABS2_FLOOR, out=power)
        np.log(power, out=power)
        # Keep both logarithms separate until subtraction to preserve rounding.
        band_db, log_den = power
        band_db -= log_den
        band_db *= dsp.DB_PER_LN_POWER
        return nd[0], nd[1], band_db

    def _response_gradients(self, dc, inv_n, inv_d):
        """Evaluate all three derivatives together for small banks, limiting scratch space for larger ones."""
        k, points = inv_n.shape
        # Flatten parameter and band into one row index for the polynomial.
        # Large banks reuse a single pair of buffers across parameters.
        batch = 3 if k <= 10 else 1
        x = np.empty((batch, k, points), dtype=np.complex128)
        y = np.empty_like(x)
        x_out = x.view(np.float64).reshape(batch * k, 2 * points)
        y_out = y.view(np.float64).reshape(batch * k, 2 * points)
        jac = np.empty((3, k, points))
        for start in range(0, 3, batch):
            block = dc[:, start:start + batch].reshape(6, batch * k)
            np.einsum("tb,tf->bf", block[:3], self._basis, out=x_out)
            np.einsum("tb,tf->bf", block[3:], self._basis, out=y_out)
            x *= inv_n
            y *= inv_d
            np.subtract(x.real, y.real, out=jac[start:start + batch])
        jac *= 2.0 * dsp.DB_PER_LN_POWER
        return jac

    def band_curves(self, x):
        """Each band's own dB response, shape (bands, grid); excludes base_eq."""
        p = np.asarray(x).reshape(-1, 3)
        coeffs = dsp.biquad_coeffs(10 ** p[:, 0], p[:, 1], 10 ** p[:, 2], self._coeff_codes, self.cfg.fs)
        return self._forward(coeffs)[2]

    def eq_db(self, x):
        return self.band_curves(x).sum(axis=0)

    def loss_from(self, eq, p):
        """The loss (no gradient) for a total response `eq` (base_eq included) and band params `p` (bands, 3).
        Same terms as __call__; lets refine() score a band removal without rebuilding the response."""
        cfg = self.cfg
        r = eq - self.delta
        r = r - np.sum(self.w * r) / self.wsum
        loss = float(np.dot(self.w * r, r) / self.wsum)
        mid_level = float(eq[self.mid].mean())
        ex = np.maximum(eq[self.cap] - mid_level - cfg.treble_boost_cap_db, 0.0)
        if ex.any():
            loss += cfg.cap_penalty * float(np.dot(ex, ex)) / self.n_cap
        loss += cfg.level_penalty * mid_level * mid_level
        g = p[:, 1]
        loss += cfg.gain_penalty * float(np.dot(g, g))
        over = np.maximum(p[:, 2] - self.log_q_soft, 0.0)
        return loss + cfg.q_penalty * float(np.dot(over, over))

    def __call__(self, x):
        if self.should_stop is not None and self.should_stop():
            raise StopRequested()
        self.evals += 1
        cfg = self.cfg
        p = x.reshape(-1, 3)
        k = p.shape[0]
        coeffs = dsp.biquad_coeffs(10 ** p[:, 0], p[:, 1], 10 ** p[:, 2], self._coeff_codes, cfg.fs)
        n, d, band_db = self._forward(coeffs)
        eq = self.base_eq + (band_db[0] if k == 1 else band_db.sum(axis=0))
        del band_db  # Release the shared log-power buffer before allocating gradients.

        # closed-form level offset (envelope theorem: gradient needs no extra term)
        r = eq - self.delta
        r = r - np.sum(self.w * r) / self.wsum
        wr = self.w * r
        loss = float(np.dot(wr, r) / self.wsum)

        # exact d(band_db)/d(theta_j) via complex-step derivatives of the coefficients
        inv_n, inv_d = np.divide(1.0, n, out=n), np.divide(1.0, d, out=d)
        dc = _coefficient_derivatives(p, self._coeff_codes, cfg.fs)
        jac = self._response_gradients(dc, inv_n, inv_d)
        grad = np.empty((k, 3))
        for j in range(3):
            grad[:, j] = (2.0 / self.wsum) * (jac[j] @ wr)

        # soft cap on treble boost relative to the EQ's own mid-band level
        mid_level = float(eq[self.mid].mean())
        # Stack as (parameter, frequency, band) to preserve the reduction
        # order of boolean indexing while averaging all three gradients.
        mid_grad = np.array([g[:, self.mid].T for g in jac]).mean(axis=1).T
        excess = eq[self.cap] - mid_level - cfg.treble_boost_cap_db
        ex = np.maximum(excess, 0.0)
        if ex.any():
            loss += cfg.cap_penalty * float(np.dot(ex, ex)) / self.n_cap
            ex_sum = ex.sum()
            for j in range(3):
                grad[:, j] += (2.0 * cfg.cap_penalty / self.n_cap) * (
                    np.asfortranarray(jac[j][:, self.cap]) @ ex - ex_sum * mid_grad[:, j])

        # keep the EQ's mid-band level near 0 dB: a broadband shift is the free level offset's job,
        # and spending shelf gain on it only wastes preamp headroom
        loss += cfg.level_penalty * mid_level * mid_level
        grad += 2.0 * cfg.level_penalty * mid_level * mid_grad

        # regularisers
        g = p[:, 1]
        loss += cfg.gain_penalty * float(np.dot(g, g))
        grad[:, 1] += 2.0 * cfg.gain_penalty * g
        over = np.maximum(p[:, 2] - self.log_q_soft, 0.0)
        loss += cfg.q_penalty * float(np.dot(over, over))
        grad[:, 2] += 2.0 * cfg.q_penalty * over

        if loss < self.best_loss:
            self.best_loss, self.best_x = loss, x.copy()
        return loss, grad.reshape(-1)


def _candidate_regions(need, w, mask, cfg: OptimizerConfig, top=6):
    """Initial (log10 fc, gain, log10 q) guesses over the residual regions with the largest weighted area."""
    need = need - np.sum(w * need) / max(float(w.sum()), 1e-12)  # level offset is free: centre first
    s = dsp.smooth_octave(need, 1 / 6)
    active = mask & (w > 0)
    sign = np.where(active, np.sign(s), 0.0)
    cuts = np.flatnonzero(np.diff(sign) != 0) + 1
    runs = []
    for a, b in zip(np.r_[0, cuts], np.r_[cuts, s.size]):
        if sign[a] != 0:
            runs.append((float(np.sum(w[a:b] * np.abs(s[a:b]))), a, b))
    runs.sort(reverse=True)
    if not runs:
        i = int(np.argmax(np.where(active, np.abs(need), -1.0)))
        runs = [(0.0, max(i - 5, 0), min(i + 5, s.size))]
    out = []
    # Narrow features (sharp peaks, deep notches) get their own start: the 1/6-octave view above flattens them.
    fine = dsp.smooth_octave(need, 1 / 48)
    score = np.where(active, w * np.abs(fine), -1.0)
    for _ in range(2):
        i = int(np.argmax(score))
        if score[i] <= 0:
            break
        half = 0.5 * abs(fine[i])
        a = i
        while a > 0 and abs(fine[a - 1]) > half and np.sign(fine[a - 1]) == np.sign(fine[i]):
            a -= 1
        b = i
        while b < fine.size - 1 and abs(fine[b + 1]) > half and np.sign(fine[b + 1]) == np.sign(fine[i]):
            b += 1
        bw = float(np.clip((b - a + 1) * GRID_OCT_STEP, 0.03, 3.0))
        q = float(np.clip(math.sqrt(2 ** bw) / (2 ** bw - 1), *_q_range(cfg)))
        fc = float(np.clip(FREQ_GRID[i], cfg.min_freq, cfg.max_freq))
        out.append(np.array([math.log10(fc), float(np.clip(fine[i], cfg.max_cut_db, cfg.max_boost_db)), math.log10(q)]))
        score[max(a - 3, 0):b + 4] = -1.0
    for _, a, b in runs[:top]:
        i = a + int(np.argmax(w[a:b] * np.abs(s[a:b])))
        fc = float(np.clip(FREQ_GRID[i], cfg.min_freq, cfg.max_freq))
        gain = float(np.clip(s[i], cfg.max_cut_db, cfg.max_boost_db))
        bw = float(np.clip(0.5 * (b - a) * GRID_OCT_STEP, 0.15, 3.0))
        q = float(np.clip(math.sqrt(2 ** bw) / (2 ** bw - 1), *_q_range(cfg)))
        out.append(np.array([math.log10(fc), gain, math.log10(q)]))
    return out


def _best_insertion(delta, base_eq, w, mask, cfg: OptimizerConfig, should_stop=None):
    """Try a single new peaking band in each candidate region (other bands frozen) and keep the best.

    Cheap: each trial is a 3-parameter problem; the existing bands enter as a fixed response.
    Returns (x or None, objective evaluations spent).
    """
    bnds = _bounds_for(0, cfg)
    best_loss, best_x, evals = math.inf, None, 0
    for x0 in _candidate_regions(delta - base_eq, w, mask, cfg):
        prob = _Problem(delta, w, [0], cfg, should_stop, base_eq=base_eq)
        x0 = np.clip(x0, [b[0] for b in bnds], [b[1] for b in bnds])
        try:
            res = minimize(prob, x0, jac=True, method="L-BFGS-B", bounds=bnds, options={"maxiter": 40})
            loss, xb = float(res.fun), res.x
        except StopRequested:
            raise _Stopped(None)
        evals += prob.evals
        if loss < best_loss:
            best_loss, best_x = loss, xb
    return best_x, evals


def _to_filters(x, codes, round_values=True) -> list:
    p = np.asarray(x).reshape(-1, 3)
    out = []
    for (u, g, v), c in zip(p, codes):
        fc, q = 10 ** u, 10 ** v
        if round_values:
            fc, g, q = round(fc, 1), round(g, 2), round(q, 3)
        out.append(PEQFilter(dsp.CODE_TYPE[int(c)], float(fc), float(g), float(q)))
    order = {"LSC": 0, "PK": 1, "HSC": 2}
    return sorted(out, key=lambda f: (order[f.type], f.fc))


MIN_AUDIBLE_GAIN_DB = 0.1


def fit(source_spl, target_spl, cfg: OptimizerConfig | None = None, valid=None, extra_weights=None,
        progress=None, should_stop=None) -> OptimizeResult:
    """Fit up to cfg.n_bands PEQ filters so source + EQ matches target (up to an overall level offset).

    progress(info: dict) is called after every band is added; should_stop() is polled during fitting.
    """
    cfg = cfg or OptimizerConfig()
    t0 = time.perf_counter()
    delta_raw = np.asarray(target_spl, dtype=np.float64) - np.asarray(source_spl, dtype=np.float64)
    delta = delta_raw.copy()
    if valid is not None and np.any(valid) and not np.all(valid):
        # Outside a file's coverage the curves only hold their edge value. Hold the *difference* there
        # instead, so smoothing can't pull meaningless values into the measured range.
        idx = np.flatnonzero(valid)
        delta = np.interp(np.arange(delta.size), idx, delta[idx])
    if cfg.smoothing:
        delta = dsp.smooth_variable(delta, cfg.smooth_oct, cfg.treble_smooth_oct)
    # Cap what the target *asks for* above the treble-cap frequency. Penalising the EQ alone left the fit
    # pressing against the limit and burning bands on a plateau there (measured: 5 of 10 bands above 9 kHz).
    asked_mid = float(np.mean(delta[dsp.band_mask(300.0, 3000.0)]))
    cap_zone = FREQ_GRID >= cfg.treble_cap_from_hz
    delta[cap_zone] = np.minimum(delta[cap_zone], asked_mid + cfg.treble_boost_cap_db)
    w = default_weights(cfg, valid)
    if extra_weights is not None:
        w = w * np.asarray(extra_weights, dtype=np.float64)
    mask = passband_mask(cfg, valid)
    n_bands = max(1, int(cfg.n_bands))

    codes: list[int] = []
    x = np.zeros(0)
    bounds: list = []
    history: list = []
    evals = 0
    stopped = False

    def eq_for(xv, cds):
        return _Problem(delta, w, cds, cfg).eq_db(xv) if cds else np.zeros_like(delta)

    def report(stage, xv, cds):
        eq = eq_for(xv, cds)
        rmse = dsp.weighted_match_rmse(eq - delta_raw, w)
        history.append((len(cds), rmse))
        if progress is not None:
            progress({"stage": stage, "bands": len(cds), "rmse": rmse, "filters": _to_filters(xv, cds),
                      "eq_db": eq, "elapsed": time.perf_counter() - t0, "history": list(history)})

    def polish(xv, cds, bnds, iters):
        nonlocal evals
        prob = _Problem(delta, w, cds, cfg, should_stop)
        try:
            res = minimize(prob, xv, jac=True, method="L-BFGS-B", bounds=bnds,
                           options={"maxiter": iters, "ftol": 1e-12, "gtol": 1e-9})
            return res.x
        except StopRequested:
            raise _Stopped(prob.best_x if prob.best_x is not None else xv)
        finally:
            evals += prob.evals

    def polish_local(xv, cds, bnds, centre, iters):
        """Re-polish only the bands nearest the new one; the rest enter as a fixed response.
        Keeps 100-band fits to seconds instead of minutes (a full polish costs O(bands) per step)."""
        nonlocal evals
        p = np.asarray(xv, dtype=np.float64).reshape(-1, 3)
        dist = np.abs(p[:, 0] - p[centre, 0]) * math.log2(10.0)  # octaves
        near = [i for i in np.argsort(dist)[:LOCAL_NEIGHBOURS] if dist[i] <= LOCAL_OCTAVES or i == centre]
        frozen = [i for i in range(len(cds)) if i not in near]
        base = _Problem(delta, w, [cds[i] for i in frozen], cfg).eq_db(p[frozen].ravel()) if frozen else None
        prob = _Problem(delta, w, [cds[i] for i in near], cfg, should_stop, base_eq=base)
        sub_bounds = [bnds[3 * i + j] for i in near for j in range(3)]

        def merged(sub):
            q = p.copy()
            q[near] = np.asarray(sub).reshape(-1, 3)
            return q.ravel()

        try:
            res = minimize(prob, p[near].ravel(), jac=True, method="L-BFGS-B", bounds=sub_bounds,
                           options={"maxiter": iters, "ftol": 1e-12, "gtol": 1e-9})
            return merged(res.x)
        except StopRequested:
            raise _Stopped(merged(prob.best_x) if prob.best_x is not None else xv)
        finally:
            evals += prob.evals

    def loss_of(xv, cds):
        nonlocal evals
        evals += 1
        return _Problem(delta, w, cds, cfg)(np.asarray(xv, dtype=np.float64))[0] if cds else math.inf

    def refine(xv, cds, bnds):
        """Move the band that helps least to wherever a band would help most, keeping each move that pays.
        Greedy insertion places early bands before it knows where later ones go; this undoes that."""
        nonlocal evals
        best = loss_of(xv, cds)
        peaking = [i for i, c in enumerate(cds) if c == 0]
        for _ in range(cfg.refine_rounds):
            if len(peaking) < 2:
                break
            p = np.asarray(xv).reshape(-1, 3)
            # the band whose removal costs least: one curve per band, then total - band_i for each check
            prob = _Problem(delta, w, cds, cfg)
            curves = prob.band_curves(p.ravel())
            total = curves.sum(axis=0)
            costs = []
            for i in peaking:
                keep = [j for j in range(len(cds)) if j != i]
                costs.append((prob.loss_from(total - curves[i], p[keep]), i))
            evals += len(peaking)
            _, worst = min(costs)
            keep = [j for j in range(len(cds)) if j != worst]
            rest = p[keep].ravel()
            rest_codes = [cds[j] for j in keep]
            try:
                x_new, n_ev = _best_insertion(delta, eq_for(rest, rest_codes), w, mask, cfg, should_stop)
                evals += n_ev
                if x_new is None:
                    break
                trial = p.copy()
                trial[worst] = x_new
                trial = polish(trial.ravel(), cds, bnds, cfg.polish_iters)
            except _Stopped as s:  # given up half way through a move: keep whichever is better, not the half move
                raise _Stopped(s.x if s.x is not None and loss_of(s.x, cds) < best else xv)
            trial_loss = loss_of(trial, cds)
            if trial_loss < best * (1 - 1e-3):
                xv, best = trial, trial_loss
            else:
                break
        return xv

    try:
        report("start", x, codes)
        if cfg.use_shelves and n_bands >= 3:
            need = delta - np.sum(w * delta) / max(w.sum(), 1e-12)
            low = mask & (FREQ_GRID <= max(cfg.min_freq * 4, 140.0))
            high = mask & (FREQ_GRID >= min(6000.0, cfg.max_freq * 0.6))
            for code, region, fc in ((1, low, 105.0), (2, high, 4000.0)):
                b = _bounds_for(code, cfg)
                g0 = float(np.clip(np.mean(need[region]) if region.any() else 0.0, *b[1]))
                x = np.r_[x, float(np.clip(math.log10(fc), *b[0])), g0, float(np.clip(math.log10(SHELF_Q_START), *b[2]))]
                codes.append(code)
                bounds += b
            x = polish(x, codes, bounds, cfg.polish_iters)
            report("shelves", x, codes)

        while len(codes) < n_bands:
            if should_stop is not None and should_stop():
                raise _Stopped(x)
            try:
                x_new, n_ev = _best_insertion(delta, eq_for(x, codes), w, mask, cfg, should_stop)
                evals += n_ev
            except _Stopped:
                raise _Stopped(x)
            x = np.r_[x, x_new]
            codes.append(0)
            bounds += _bounds_for(0, cfg)
            k = len(codes)
            if k <= FULL_POLISH_MAX_BANDS:
                x = polish(x, codes, bounds, cfg.polish_iters)
            else:
                x = polish_local(x, codes, bounds, k - 1, cfg.polish_iters)
                if (k - FULL_POLISH_MAX_BANDS) % REFRESH_EVERY == 0:
                    x = polish(x, codes, bounds, 30)
            report(f"band {k}/{n_bands}", x, codes)

        k = len(codes)
        if k <= FULL_POLISH_MAX_BANDS and cfg.refine_rounds > 0:
            x = refine(x, codes, bounds)
        x = polish(x, codes, bounds, cfg.final_iters if k <= FULL_POLISH_MAX_BANDS
                   else max(100, cfg.final_iters * FULL_POLISH_MAX_BANDS // k))
    except _Stopped as s:
        x = s.x if s.x is not None else x
        stopped = True

    fitted = _to_filters(x, codes)
    filters = [f for f in fitted if abs(f.gain) >= MIN_AUDIBLE_GAIN_DB]
    eq = dsp.cascade_db(filters, fs=cfg.fs)
    rmse = dsp.weighted_match_rmse(eq - delta_raw, w)
    if history and history[-1][0] == len(codes):
        history[-1] = (len(codes), rmse)
    offset = float(np.sum(w * (delta_raw - eq)) / max(w.sum(), 1e-12))
    return OptimizeResult(filters=filters, eq_db=eq, level_offset_db=offset, rmse_db=rmse,
                          rmse_unweighted_db=dsp.match_rmse(eq - delta_raw, mask), weights=w,
                          history=history, stopped=stopped, seconds=time.perf_counter() - t0, evaluations=evals,
                          requested_bands=n_bands, dropped_bands=len(fitted) - len(filters))
