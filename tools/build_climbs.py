"""Build table-scale 3D models of famous cycling climbs from open data.

Inputs (all open data):
  - route: OpenStreetMap road geometry exported as GPX (ODbL), in data/gpx/
  - terrain: Copernicus DEM GLO-30 tiles (free licence, attribution required)

Outputs per climb, in app/src/main/assets/climbs/<id>/:
  - terrain.glb  terrain mesh with baked hillshade + hypsometric colour (vertex colours)
  - route.glb    the road as a tube coloured by gradient class
  - climb.json   profile, stats, km markers, model-space route points, sources

Model space: metres east (x), up (y), south (z) around the route centre, divided by
`scale_m` so the longest horizontal side of the terrain is 1.0 model unit. The app
multiplies by its table size. Vertical exaggeration is applied in the app, never baked in.

Usage: python tools/build_climbs.py <dem_dir> <out_assets_dir>
"""
import json
import math
import os
import re
import struct
import sys

import numpy as np
import tifffile

HERE = os.path.dirname(os.path.abspath(__file__))
GPX_DIR = os.path.join(HERE, "..", "data", "gpx")

CLIMBS = [
    # id, gpx, display name, region, country, reverse (start must be the bottom)
    ("angliru", "puerto-angliru.gpx", "Alto de l'Angliru", "Asturias", "Spain"),
    ("covadonga", "puerto-covadonga.gpx", "Lagos de Covadonga", "Asturias", "Spain"),
    ("alpe-dhuez", "puerto-alpe-dhuez.gpx", "Alpe d'Huez", "Isère", "France"),
    ("ventoux", "puerto-ventoux.gpx", "Mont Ventoux (Bédoin)", "Vaucluse", "France"),
    ("tourmalet", "puerto-tourmalet.gpx", "Col du Tourmalet", "Hautes-Pyrénées", "France"),
    ("stelvio", "puerto-stelvio.gpx", "Passo dello Stelvio", "Lombardy", "Italy"),
]

GRID = 201            # terrain vertices per side (80k triangles: fits the Shared Space budget of 175k)
MARGIN_M = 900.0      # terrain margin around the route bounding box
STEP_M = 20.0         # route resampling step
SMOOTH_M = 200.0      # gradient smoothing window (DSM noise from trees and buildings)
GRADE_CLASSES = [     # upper bound (%), colour (sRGB 0-1, shared with the app's charts), label
    (3.0, (0.30, 0.69, 0.31), "0-3%"),
    (6.0, (0.80, 0.86, 0.22), "3-6%"),
    (9.0, (1.00, 0.76, 0.03), "6-9%"),
    (12.0, (0.96, 0.49, 0.00), "9-12%"),
    (15.0, (0.90, 0.22, 0.21), "12-15%"),
    (1e9, (0.42, 0.11, 0.60), ">15%"),
]
EARTH_R = 6371008.8


# ---------------------------------------------------------------- DEM
class Dem:
    """Mosaic of Copernicus GLO-30 1x1 degree tiles, sampled bilinearly in lat/lon."""

    def __init__(self, dem_dir):
        self.dir = dem_dir
        self.cache = {}

    def _tile(self, lat0, lon0):
        key = (lat0, lon0)
        if key not in self.cache:
            ns = "N" if lat0 >= 0 else "S"
            ew = "E" if lon0 >= 0 else "W"
            name = f"Copernicus_DSM_COG_10_{ns}{abs(lat0):02d}_00_{ew}{abs(lon0):03d}_00_DEM"
            path = os.path.join(self.dir, name + ".tif")
            if not os.path.exists(path):
                raise FileNotFoundError(path)
            with tifffile.TiffFile(path) as tf:
                page = tf.pages[0]
                arr = page.asarray().astype(np.float64)
                tags = page.tags
                scale = tags["ModelPixelScaleTag"].value
                tie = tags["ModelTiepointTag"].value
            # pixel (i, j) centre -> lon = tie_x + (j + 0.5) * sx, lat = tie_y - (i + 0.5) * sy
            self.cache[key] = (arr, tie[3], tie[4], scale[0], scale[1])
        return self.cache[key]

    def sample(self, lat, lon):
        lat = np.asarray(lat, dtype=np.float64)
        lon = np.asarray(lon, dtype=np.float64)
        out = np.full(lat.shape, np.nan)
        lat0s = np.floor(lat).astype(int)
        lon0s = np.floor(lon).astype(int)
        for la0, lo0 in set(zip(lat0s.ravel().tolist(), lon0s.ravel().tolist())):
            m = (lat0s == la0) & (lon0s == lo0)
            arr, x0, y0, sx, sy = self._tile(la0, lo0)
            fj = (lon[m] - x0) / sx - 0.5
            fi = (y0 - lat[m]) / sy - 0.5
            fj = np.clip(fj, 0, arr.shape[1] - 1.000001)
            fi = np.clip(fi, 0, arr.shape[0] - 1.000001)
            j0 = np.floor(fj).astype(int)
            i0 = np.floor(fi).astype(int)
            dj = fj - j0
            di = fi - i0
            v = (arr[i0, j0] * (1 - di) * (1 - dj) + arr[i0, j0 + 1] * (1 - di) * dj
                 + arr[i0 + 1, j0] * di * (1 - dj) + arr[i0 + 1, j0 + 1] * di * dj)
            out[m] = v
        return out


# ---------------------------------------------------------------- geometry helpers
def read_gpx(path):
    t = open(path, encoding="utf-8").read()
    pts = re.findall(r'<trkpt[^>]*lat="([-0-9.]+)"[^>]*lon="([-0-9.]+)"', t)
    return np.array([[float(a), float(b)] for a, b in pts])


def to_local(lat, lon, lat_c, lon_c):
    """Equirectangular projection around the centre: x east, z south (metres)."""
    x = np.radians(lon - lon_c) * EARTH_R * math.cos(math.radians(lat_c))
    z = -np.radians(lat - lat_c) * EARTH_R
    return x, z


def from_local(x, z, lat_c, lon_c):
    lat = lat_c - np.degrees(z / EARTH_R)
    lon = lon_c + np.degrees(x / (EARTH_R * math.cos(math.radians(lat_c))))
    return lat, lon


def resample(x, z, step):
    seg = np.hypot(np.diff(x), np.diff(z))
    s = np.concatenate([[0], np.cumsum(seg)])
    n = int(s[-1] // step) + 1
    si = np.linspace(0, s[-1], n)
    return np.interp(si, s, x), np.interp(si, s, z), si


def smooth(v, window_pts):
    if window_pts < 3:
        return v
    k = np.ones(window_pts) / window_pts
    pad = window_pts // 2
    vp = np.pad(v, (pad, pad), mode="edge")
    return np.convolve(vp, k, mode="valid")[: len(v)]


def srgb_to_linear(c):
    c = np.asarray(c, dtype=float)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def grade_class(g):
    for i, (ub, _, _) in enumerate(GRADE_CLASSES):
        if g < ub:
            return i
    return len(GRADE_CLASSES) - 1


# ---------------------------------------------------------------- glTF writer
def write_glb(path, primitives, images=()):
    """Write a single-mesh GLB.

    primitives: list of dicts with POSITION, NORMAL, indices and optional COLOR_0 (RGBA) / TEXCOORD_0,
    plus a material dict {"color": (r,g,b,a), "texture": image index or None, "unlit": bool}.
    images: list of PNG byte strings embedded in the binary chunk.
    """
    buf = bytearray()
    views, accessors, materials, prims = [], [], [], []

    def add_view(data, target=None):
        while len(buf) % 4:
            buf.append(0)
        off = len(buf)
        buf.extend(data)
        v = {"buffer": 0, "byteOffset": off, "byteLength": len(data)}
        if target:
            v["target"] = target
        views.append(v)
        return len(views) - 1

    def add_accessor(arr, ctype, typ, target, minmax=False):
        vi = add_view(arr.tobytes(), target)
        a = {"bufferView": vi, "componentType": ctype, "count": int(arr.shape[0]), "type": typ}
        if minmax:
            a["min"] = arr.min(0).tolist()
            a["max"] = arr.max(0).tolist()
        accessors.append(a)
        return len(accessors) - 1

    for pr in primitives:
        attrs = {
            "POSITION": add_accessor(np.ascontiguousarray(pr["POSITION"], np.float32), 5126, "VEC3", 34962, True),
            "NORMAL": add_accessor(np.ascontiguousarray(pr["NORMAL"], np.float32), 5126, "VEC3", 34962),
        }
        if pr.get("TEXCOORD_0") is not None:
            attrs["TEXCOORD_0"] = add_accessor(np.ascontiguousarray(pr["TEXCOORD_0"], np.float32), 5126, "VEC2", 34962)
        if pr.get("COLOR_0") is not None:
            attrs["COLOR_0"] = add_accessor(np.ascontiguousarray(pr["COLOR_0"], np.float32), 5126, "VEC4", 34962)
        ind = add_accessor(np.ascontiguousarray(pr["indices"], np.uint32), 5125, "SCALAR", 34963)
        m = pr["material"]
        pbr = {"baseColorFactor": list(m.get("color", (1, 1, 1, 1))), "metallicFactor": 0.0,
               "roughnessFactor": m.get("roughness", 0.95)}
        if m.get("texture") is not None:
            pbr["baseColorTexture"] = {"index": m["texture"]}
        mat = {"pbrMetallicRoughness": pbr, "doubleSided": False}
        if m.get("unlit"):
            mat["extensions"] = {"KHR_materials_unlit": {}}
        materials.append(mat)
        prims.append({"attributes": attrs, "indices": ind, "material": len(materials) - 1})

    img_entries = []
    for png in images:
        img_entries.append({"bufferView": add_view(png), "mimeType": "image/png"})

    gltf = {
        "asset": {"version": "2.0", "generator": "pico-climbs build_climbs.py"},
        "scene": 0, "scenes": [{"nodes": [0]}], "nodes": [{"mesh": 0}],
        "meshes": [{"primitives": prims}], "materials": materials,
        "buffers": [{"byteLength": len(buf)}], "bufferViews": views, "accessors": accessors,
    }
    if any(m.get("extensions") for m in materials):
        gltf["extensionsUsed"] = ["KHR_materials_unlit"]
    if img_entries:
        gltf["images"] = img_entries
        gltf["samplers"] = [{"magFilter": 9729, "minFilter": 9987, "wrapS": 33071, "wrapT": 33071}]
        gltf["textures"] = [{"source": i, "sampler": 0} for i in range(len(img_entries))]
    while len(buf) % 4:
        buf.append(0)
    js = json.dumps(gltf, separators=(",", ":")).encode()
    js += b" " * ((4 - len(js) % 4) % 4)
    total = 12 + 8 + len(js) + 8 + len(buf)
    with open(path, "wb") as f:
        f.write(struct.pack("<III", 0x46546C67, 2, total))
        f.write(struct.pack("<II", len(js), 0x4E4F534A))
        f.write(js)
        f.write(struct.pack("<II", len(buf), 0x004E4942))
        f.write(bytes(buf))


def vertex_normals(pos, idx):
    tri = pos[idx.reshape(-1, 3)]
    fn = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
    vn = np.zeros_like(pos)
    for k in range(3):
        np.add.at(vn, idx.reshape(-1, 3)[:, k], fn)
    ln = np.linalg.norm(vn, axis=1, keepdims=True)
    ln[ln == 0] = 1
    return vn / ln


# ---------------------------------------------------------------- terrain colours
HYPSO = [  # (fraction of local relief, linear RGB)
    (0.00, (0.20, 0.36, 0.20)),
    (0.30, (0.36, 0.50, 0.27)),
    (0.55, (0.62, 0.60, 0.40)),
    (0.78, (0.66, 0.56, 0.47)),
    (0.92, (0.80, 0.78, 0.76)),
    (1.00, (0.97, 0.97, 0.98)),
]


HYPSO_ABS = [  # absolute elevation (m), sRGB 0-1: same palette for every climb so they compare honestly
    (0, (0.33, 0.50, 0.30)),
    (400, (0.47, 0.60, 0.36)),
    (900, (0.67, 0.69, 0.45)),
    (1400, (0.74, 0.65, 0.49)),
    (1900, (0.66, 0.58, 0.52)),
    (2400, (0.79, 0.77, 0.75)),
    (2900, (0.97, 0.97, 0.98)),
]


def hypso_abs(h):
    out = np.zeros(h.shape + (3,))
    xs = np.array([e for e, _ in HYPSO_ABS], dtype=float)
    for ch in range(3):
        out[..., ch] = np.interp(h, xs, [c[ch] for _, c in HYPSO_ABS])
    return out


def hypso(t):
    t = np.clip(t, 0, 1)
    out = np.zeros(t.shape + (3,))
    for (t0, c0), (t1, c1) in zip(HYPSO[:-1], HYPSO[1:]):
        m = (t >= t0) & (t <= t1)
        f = ((t[m] - t0) / (t1 - t0))[:, None]
        out[m] = np.array(c0) * (1 - f) + np.array(c1) * f
    return out


TEX = 1024  # terrain texture size (pixels per side)
HF_N = 41   # heightfield resolution exported to climb.json


def terrain_texture(dem, gx, gz, lat_c, lon_c, base, rx, rz):
    """Bake a cartographic texture: hypsometric tint x multi-directional hillshade, contours, route halo."""
    import io
    from PIL import Image, ImageDraw, ImageFilter

    tx = np.linspace(gx[0], gx[-1], TEX)
    tz = np.linspace(gz[0], gz[-1], TEX)
    TX, TZ = np.meshgrid(tx, tz)
    h = dem.sample(*from_local(TX, TZ, lat_c, lon_c))
    h = np.where(np.isnan(h), np.nanmin(h), h)
    cell = (tx[-1] - tx[0]) / (TEX - 1)
    # light Gaussian smoothing for shading only: the 30 m DEM upsampled bilinearly leaves faceting
    sig = max(1.0, 30.0 / cell * 0.6)
    k = np.exp(-0.5 * (np.arange(-int(3 * sig), int(3 * sig) + 1) / sig) ** 2)
    k /= k.sum()
    hs = np.apply_along_axis(lambda r: np.convolve(np.pad(r, len(k) // 2, mode="edge"), k, "valid"), 1, h)
    hs = np.apply_along_axis(lambda r: np.convolve(np.pad(r, len(k) // 2, mode="edge"), k, "valid"), 0, hs)
    dzdx = np.gradient(hs, cell, axis=1)
    dzdz = np.gradient(hs, cell, axis=0)
    nx, ny, nz = -dzdx, np.ones_like(h), -dzdz
    ln = np.sqrt(nx * nx + ny * ny + nz * nz)
    nx, ny, nz = nx / ln, ny / ln, nz / ln

    def lamb(az_deg, alt_deg):
        az, alt = math.radians(az_deg), math.radians(alt_deg)
        # x east, z south; azimuth measured clockwise from north
        lx, ly, lz = math.sin(az) * math.cos(alt), math.sin(alt), -math.cos(az) * math.cos(alt)
        return np.clip(nx * lx + ny * ly + nz * lz, 0, 1)

    shade = 0.55 * lamb(315, 40) + 0.25 * lamb(270, 55) + 0.20 * lamb(0, 60)
    shade = 0.22 + 0.95 * shade
    rgb = hypso_abs(h) * shade[..., None]

    # contour lines every 100 m, emphasised every 500 m
    for step, strength in ((100.0, 0.78), (500.0, 0.55)):
        lvl = np.floor(h / step)
        edge = np.zeros_like(h, dtype=bool)
        edge[:, 1:] |= lvl[:, 1:] != lvl[:, :-1]
        edge[1:, :] |= lvl[1:, :] != lvl[:-1, :]
        rgb[edge] *= strength

    img = Image.fromarray((np.clip(rgb, 0, 1) * 255).astype(np.uint8), "RGB")
    # soft dark halo where the road runs, so the coloured tube reads clearly from any angle
    halo = Image.new("L", (TEX, TEX), 0)
    dr = ImageDraw.Draw(halo)
    px = (rx - tx[0]) / (tx[-1] - tx[0]) * (TEX - 1)
    pz = (rz - tz[0]) / (tz[-1] - tz[0]) * (TEX - 1)
    dr.line(list(zip(px.tolist(), pz.tolist())), fill=190, width=7, joint="curve")
    halo = halo.filter(ImageFilter.GaussianBlur(3))
    dark = Image.new("RGB", (TEX, TEX), (20, 18, 16))
    img = Image.composite(dark, img, halo)
    out = io.BytesIO()
    img.save(out, "PNG", optimize=True)
    return out.getvalue()


# ---------------------------------------------------------------- main build
def build(dem, cid, gpx, name, region, country, out_dir):
    ll = read_gpx(os.path.join(GPX_DIR, gpx))
    lat_c = float((ll[:, 0].min() + ll[:, 0].max()) / 2)
    lon_c = float((ll[:, 1].min() + ll[:, 1].max()) / 2)
    x, z = to_local(ll[:, 0], ll[:, 1], lat_c, lon_c)
    rx, rz, rs = resample(x, z, STEP_M)
    rlat, rlon = from_local(rx, rz, lat_c, lon_c)
    re_ = dem.sample(rlat, rlon)
    if re_[0] > re_[-1]:  # make the route run uphill
        rx, rz, re_ = rx[::-1], rz[::-1], re_[::-1]
        rs = rs[-1] - rs[::-1]
    w = max(3, int(SMOOTH_M / STEP_M) | 1)
    es = smooth(re_, w)
    grade = np.gradient(es, rs) * 100.0

    # summary stats on 1 km and 100 m windows
    length = float(rs[-1])
    gain = float(np.sum(np.clip(np.diff(es), 0, None)))
    net = float(es[-1] - es[0])
    def window_max(win_m):
        k = int(win_m / STEP_M)
        if k >= len(es):
            return net / length * 100
        return float(np.max((es[k:] - es[:-k]) / (rs[k:] - rs[:-k])) * 100)
    max_1km = window_max(1000.0)
    max_100m = window_max(100.0)

    # terrain grid (square) around the route
    half = max(rx.max() - rx.min(), rz.max() - rz.min()) / 2 + MARGIN_M
    cx = (rx.max() + rx.min()) / 2
    cz = (rz.max() + rz.min()) / 2
    gx = np.linspace(cx - half, cx + half, GRID)
    gz = np.linspace(cz - half, cz + half, GRID)
    GX, GZ = np.meshgrid(gx, gz)
    glat, glon = from_local(GX, GZ, lat_c, lon_c)
    H = dem.sample(glat, glon)
    if np.isnan(H).any():
        H = np.where(np.isnan(H), np.nanmin(H), H)
    base = float(H.min())
    scale_m = 2 * half  # model unit = this many metres

    # model coordinates: centre at grid centre, y = height above terrain minimum
    def m(xx, yy, zz):
        return np.stack([(xx - cx) / scale_m, (yy - base) / scale_m, (zz - cz) / scale_m], axis=-1)

    pos = m(GX, H, GZ).reshape(-1, 3)
    ii, jj = np.meshgrid(np.arange(GRID - 1), np.arange(GRID - 1), indexing="ij")
    a = (ii * GRID + jj).ravel()
    b = a + 1
    c = a + GRID
    d = c + 1
    idx = np.stack([a, c, b, b, c, d], axis=1).ravel()
    nrm = vertex_normals(pos, idx)
    uv = np.stack([(GX - gx[0]) / (gx[-1] - gx[0]), (GZ - gz[0]) / (gz[-1] - gz[0])], axis=-1).reshape(-1, 2)
    png = terrain_texture(dem, gx, gz, lat_c, lon_c, base, rx, rz)

    # skirt: close the sides down to a base plate so the model reads as a solid block
    skirt_depth = 0.035
    edge = np.concatenate([np.arange(GRID), np.arange(GRID) * GRID + GRID - 1,
                           (GRID - 1) * GRID + np.arange(GRID)[::-1], (np.arange(GRID) * GRID)[::-1]])
    top = pos[edge]
    bot = top.copy()
    bot[:, 1] = -skirt_depth
    ne = len(edge)
    spos = np.concatenate([top, bot])
    sidx = []
    for k in range(ne - 1):
        t0, t1, b0, b1 = k, k + 1, ne + k, ne + k + 1
        sidx += [t0, t1, b0, t1, b1, b0]  # outward-facing (counter-clockwise seen from outside)
    snrm = np.zeros_like(spos)
    for k in range(ne):
        nvec = np.array([top[k][0], 0.0, top[k][2]])
        nvec /= np.linalg.norm(nvec) or 1
        snrm[k] = snrm[ne + k] = nvec
    # darker towards the bottom, like a carved wooden base
    scol = np.ones((2 * ne, 4))
    scol[:ne, :3] = srgb_to_linear((0.36, 0.32, 0.28))
    scol[ne:, :3] = srgb_to_linear((0.16, 0.14, 0.12))
    # base plate underneath
    hb = 0.5
    bpos = np.array([[-hb, -skirt_depth, -hb], [hb, -skirt_depth, -hb], [hb, -skirt_depth, hb], [-hb, -skirt_depth, hb]])
    bidx = np.array([0, 1, 2, 0, 2, 3])
    bnrm = np.tile([0, -1.0, 0], (4, 1))
    bcol = np.tile([*srgb_to_linear((0.14, 0.12, 0.10)), 1.0], (4, 1))

    os.makedirs(out_dir, exist_ok=True)
    write_glb(os.path.join(out_dir, "terrain.glb"), [
        {"POSITION": pos, "NORMAL": nrm, "TEXCOORD_0": uv, "indices": idx,
         "material": {"texture": 0, "unlit": True}},
        {"POSITION": np.concatenate([spos, bpos]), "NORMAL": np.concatenate([snrm, bnrm]),
         "COLOR_0": np.concatenate([scol, bcol]),
         "indices": np.concatenate([np.array(sidx), bidx + 2 * ne]),
         "material": {"unlit": True}},
    ], images=[png])

    # route tube following the terrain, lifted a little so it never sinks into the mesh
    rh = dem.sample(*from_local(rx, rz, lat_c, lon_c))
    lift_m = 0.004 * scale_m
    rp = m(rx, np.maximum(rh, re_) + lift_m, rz)
    radius = 0.0035
    sides = 8
    tpos, tcol, tidx = [], [], []
    for k in range(len(rp)):
        tng = rp[min(k + 1, len(rp) - 1)] - rp[max(k - 1, 0)]
        tng /= np.linalg.norm(tng) or 1
        up = np.array([0, 1.0, 0])
        side = np.cross(tng, up)
        side /= np.linalg.norm(side) or 1
        upv = np.cross(side, tng)
        cls = grade_class(grade[k])
        cc = tuple(srgb_to_linear(GRADE_CLASSES[cls][1]))  # glTF vertex colours are linear
        for s in range(sides):
            ang = 2 * math.pi * s / sides
            off = side * math.cos(ang) * radius + upv * math.sin(ang) * radius
            tpos.append(rp[k] + off)
            tcol.append((*cc, 1.0))
    for k in range(len(rp) - 1):
        for s in range(sides):
            a0 = k * sides + s
            a1 = k * sides + (s + 1) % sides
            b0 = a0 + sides
            b1 = a1 + sides
            tidx += [a0, b0, a1, a1, b0, b1]
    tpos = np.array(tpos)
    tidx = np.array(tidx)
    write_glb(os.path.join(out_dir, "route.glb"), [
        {"POSITION": tpos, "NORMAL": vertex_normals(tpos, tidx), "COLOR_0": np.array(tcol), "indices": tidx,
         "material": {"unlit": True}}])

    # coarse heightfield sampled from the render grid
    hsel = np.linspace(0, GRID - 1, HF_N).round().astype(int)
    hf = pos.reshape(GRID, GRID, 3)[np.ix_(hsel, hsel)][..., 1]

    # profile every 100 m for the panel, km markers, segment classes
    k100 = max(1, int(100 / STEP_M))
    prof = []
    for k in range(0, len(rs), k100):
        prof.append({"d": round(float(rs[k]), 1), "e": round(float(es[k]), 1),
                     "g": round(float(grade[k]), 1),
                     "p": [round(float(v), 5) for v in rp[k]]})
    if prof[-1]["d"] != round(length, 1):
        prof.append({"d": round(length, 1), "e": round(float(es[-1]), 1), "g": round(float(grade[-1]), 1),
                     "p": [round(float(v), 5) for v in rp[-1]]})
    km = []
    for kk in range(1, int(length // 1000) + 1):
        j = int(np.argmin(np.abs(rs - kk * 1000)))
        jn = int(np.argmin(np.abs(rs - min(length, kk * 1000 + 1000))))
        km.append({"km": kk, "p": [round(float(v), 5) for v in rp[j]],
                   "next_km_grade": round(float((es[jn] - es[j]) / max(1.0, rs[jn] - rs[j]) * 100), 1)})
    summary = {
        "id": cid, "name": name, "region": region, "country": country,
        "length_m": round(length), "start_elev_m": round(float(es[0])), "summit_elev_m": round(float(es[-1])),
        "net_gain_m": round(net), "total_gain_m": round(gain),
        "avg_grade_pct": round(net / length * 100, 1),
        "max_1km_grade_pct": round(max_1km, 1), "max_100m_grade_pct": round(max_100m, 1),
        "model": {"scale_m": round(scale_m, 2), "terrain_min_elev_m": round(base, 1),
                  "terrain_max_elev_m": round(float(H.max()), 1)},
        "grade_classes": [{"max": (c[0] if c[0] < 1e8 else None), "rgb": c[1], "label": c[2]} for c in GRADE_CLASSES],
        "profile": prof, "km_markers": km,
        # coarse heightfield (model units) for cheap collision / picking in the app: n x n over x,z in [-0.5, 0.5]
        "heightfield": {"n": HF_N, "h": [round(float(v), 5) for v in hf.ravel()]},
        "sources": {
            "route": "© OpenStreetMap contributors, ODbL 1.0 (road geometry)",
            "terrain": "Copernicus DEM GLO-30, © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH "
                       "2014-2018, provided under COPERNICUS by the European Union and ESA",
            "method": f"Elevation sampled from the DEM every {STEP_M:.0f} m and smoothed over {SMOOTH_M:.0f} m; "
                      "figures can differ from official climb sheets.",
        },
    }
    with open(os.path.join(out_dir, "climb.json"), "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, separators=(",", ":"))
    return summary


def main(dem_dir, out_assets):
    dem = Dem(dem_dir)
    index = []
    for cid, gpx, name, region, country in CLIMBS:
        s = build(dem, cid, gpx, name, region, country, os.path.join(out_assets, "climbs", cid))
        index.append({k: s[k] for k in ("id", "name", "region", "country", "length_m", "summit_elev_m",
                                        "net_gain_m", "avg_grade_pct", "max_1km_grade_pct", "max_100m_grade_pct")})
        print(f"{cid:11s} {s['length_m']/1000:5.1f} km  {s['start_elev_m']:5d} -> {s['summit_elev_m']:5d} m  "
              f"+{s['net_gain_m']} m  avg {s['avg_grade_pct']}%  max1km {s['max_1km_grade_pct']}%  "
              f"max100m {s['max_100m_grade_pct']}%  scale {s['model']['scale_m']} m/unit")
    with open(os.path.join(out_assets, "climbs", "index.json"), "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main(*sys.argv[1:3])
