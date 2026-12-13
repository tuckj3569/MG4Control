"""Render cohesive MG4Control v3.0 Cycles AgX 2.5D layered assets and manifest.

Supports:
  --draft            Fast 960x360 12-sample preview renders across Day/Night + stitched contact sheet
  --only <view>      Render only one view: driving | cruising | cabin | parked | wheels
  --paint <id>       Paint key from PAINTS (default: volcano_orange_nfz)
  --theme <mode>     dark | light | both (default: both)
  --out-dir <path>   Output directory for raw PNG renders + manifest_raw.json
"""
import argparse
import json
import math
import sys
from pathlib import Path

import bmesh
import bpy
from bpy_extras.object_utils import world_to_camera_view
from mathutils import Euler, Matrix, Vector

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import scene_builder as sb


def load_config() -> dict:
    return json.loads((SCRIPT_DIR / "v3_scene_config.json").read_text(encoding="utf-8"))


def split_wheels_and_brakes():
    """Separate wheels (polySurface387 + llantas1) into 4 corner collections."""
    wheel_objs = {"FL": [], "FR": [], "RL": [], "RR": []}
    for src_name in ("polySurface387", "llantas1"):
        src = bpy.data.objects.get(src_name)
        if not src:
            continue
        mw = src.matrix_world.copy()
        bm_orig = bmesh.new()
        bm_orig.from_mesh(src.data)
        bm_orig.verts.ensure_lookup_table()
        for q in ("FL", "FR", "RL", "RR"):
            bm = bm_orig.copy()
            to_del = []
            for v in bm.verts:
                w = mw @ v.co
                vq = ("F" if w.y < 0 else "R") + ("L" if w.x < 0 else "R")
                if vq != q:
                    to_del.append(v)
            bmesh.ops.delete(bm, geom=to_del, context="VERTS")
            mesh = bpy.data.meshes.new(f"{src_name}_{q}")
            bm.to_mesh(mesh)
            bm.free()
            obj = bpy.data.objects.new(f"{src_name}_{q}", mesh)
            obj.matrix_world = mw
            for m in src.data.materials:
                obj.data.materials.append(m)
            bpy.context.collection.objects.link(obj)
            wheel_objs[q].append(obj)
        bm_orig.free()
        src.hide_render = True
        src.hide_viewport = True

    centers = {}
    for q, objs in wheel_objs.items():
        pts = []
        for o in objs:
            mw = o.matrix_world
            for v in o.data.vertices:
                pts.append(mw @ v.co)
        mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
        mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
        centers[q] = 0.5 * (mn + mx)
    return wheel_objs, centers


def setup_camera_look(cam_obj, cam_pos: Vector, tgt_pos: Vector, lens_mm: float = None,
                      ortho_scale: float = None, up_vec: Vector = Vector((0.0, 0.0, 1.0))):
    cam_data = cam_obj.data
    if ortho_scale is not None:
        cam_data.type = "ORTHO"
        cam_data.ortho_scale = ortho_scale
    else:
        cam_data.type = "PERSP"
        cam_data.lens = lens_mm or 45.0

    forward = (tgt_pos - cam_pos).normalized()
    right = forward.cross(up_vec).normalized()
    true_up = right.cross(forward).normalized()
    rot_mat = Euler().to_matrix()
    rot_mat[0][0], rot_mat[1][0], rot_mat[2][0] = right.x, right.y, right.z
    rot_mat[0][1], rot_mat[1][1], rot_mat[2][1] = true_up.x, true_up.y, true_up.z
    rot_mat[0][2], rot_mat[1][2], rot_mat[2][2] = -forward.x, -forward.y, -forward.z

    cam_obj.location = cam_pos
    cam_obj.rotation_mode = "QUATERNION"
    cam_obj.rotation_quaternion = rot_mat.to_quaternion()
    bpy.context.view_layer.update()


def project_px(scene, cam_obj, world_pt: Vector, res_w: int, res_h: int):
    co = world_to_camera_view(scene, cam_obj, world_pt)
    return [round(co.x * res_w, 2), round((1.0 - co.y) * res_h, 2), round(co.z, 3)]


def wheel_basis_px(scene, cam_obj, center: Vector, is_left: bool, tire_radius_m: float, res_w: int, res_h: int):
    c_px = project_px(scene, cam_obj, center, res_w, res_h)
    u_pt = center + Vector((0.0, -tire_radius_m, 0.0))
    v_pt = center + Vector((0.0, 0.0, -tire_radius_m))
    u_px = project_px(scene, cam_obj, u_pt, res_w, res_h)
    v_px = project_px(scene, cam_obj, v_pt, res_w, res_h)
    return {
        "center": c_px[:2],
        "depth": c_px[2],
        "u": [round(u_px[0] - c_px[0], 2), round(u_px[1] - c_px[1], 2)],
        "v": [round(v_px[0] - c_px[0], 2), round(v_px[1] - c_px[1], 2)],
        "side": "L" if is_left else "R",
    }


def polish_paint_for_v3(paint_key: str):
    """Smooth clearcoat + micro-flake polish so renders have rich liquid gloss without aliasing grain."""
    sb.apply_paint(paint_key)
    body = bpy.data.objects["Carroceria"]
    mat = body.data.materials[0]
    if mat and mat.use_nodes:
        for node in mat.node_tree.nodes:
            if node.type == "TEX_VORONOI":
                node.inputs["Scale"].default_value = 36000.0
            elif node.type == "MAP_RANGE":
                node.inputs["To Min"].default_value = 0.155
                node.inputs["To Max"].default_value = 0.172


def set_wheel_visibility(wheel_objs, visible_corners):
    """Show listed corners fully; hide non-listed corners from camera/glossy while keeping floor shadow."""
    for q, objs in wheel_objs.items():
        vis = q in visible_corners
        for o in objs:
            o.hide_render = False
            o.hide_viewport = False
            o.visible_camera = vis
            o.visible_diffuse = vis
            o.visible_glossy = vis
            o.visible_transmission = vis
            o.visible_volume_scatter = vis
            o.visible_shadow = True


def build_interior_backing_shell():
    """Watertight dark #101216 core inside the lower/mid cabin ONLY for Parked ajar-door views."""
    bpy.ops.mesh.primitive_cube_add(size=1.0, location=(0.0, 0.25, 0.62))
    blk = bpy.context.active_object
    blk.name = "V3_InteriorBackingBlock"
    blk.scale = (1.12, 1.85, 0.44)
    mat = bpy.data.materials.new("V3_DarkInteriorBlockMat")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    p = nt.nodes.new("ShaderNodeBsdfPrincipled")
    p.inputs["Base Color"].default_value = (0.004, 0.005, 0.007, 1.0)
    p.inputs["Roughness"].default_value = 0.88
    p.inputs["Specular IOR Level"].default_value = 0.06
    nt.links.new(p.outputs["BSDF"], out.inputs["Surface"])
    blk.data.materials.append(mat)
    # Disabled everywhere except Parked
    blk.hide_render = True
    blk.hide_viewport = True
    return blk


def build_cabin_top_light(is_light: bool):
    """Overhead area fill light active ONLY during the Cabin orthographic top-down cutaway."""
    ld = bpy.data.lights.new("V3_CabinTopFill", type="AREA")
    ld.shape = "RECTANGLE"
    ld.size = 2.6
    ld.size_y = 3.6
    ld.energy = 280.0 if is_light else 190.0
    ld.color = (0.97, 0.99, 1.0)
    ld.spread = math.radians(105.0)
    lo = bpy.data.objects.new("V3_CabinTopFill", ld)
    bpy.context.collection.objects.link(lo)
    lo.location = Vector((0.0, 0.12, 4.1))
    lo.rotation_euler = (0.0, 0.0, 0.0)
    lo.visible_camera = False
    lo.hide_render = True
    return lo


def split_closures_for_parked():
    """Separate the 6 MG4 closure assemblies cleanly into pivot-local meshes with zero closed offset."""
    closures_cfg = {
        "fl": {
            "pivot": Vector((-0.89, -0.78, 0.75)),
            "axis": Vector((0.0, 0.0, 1.0)),   # (+Z) x (0,+1,0) = (-X, 0, 0) outward on -X flank
            "angle_deg": 23.0,
            "match": lambda mn, mx, mname: (
                (mname == "Carroceria" and mn.x < -0.70 and mx.x < -0.60 and -0.85 < mn.y and mx.y < 0.36 and mn.z > 0.32) or
                (mname == "Cristales" and mn.x < -0.58 and -0.75 < mn.y and mx.y < 0.38) or
                (mname == "Postes" and mn.x < -0.58 and -0.82 < mn.y and mx.y < 0.40 and mn.z > 0.95) or
                (mname == "polySurface638" and mn.x < -0.80 and -0.80 < mn.y and mx.y < 0.30 and mn.z > 0.28) or
                (mname == "Espejos" and mx.x < -0.75)
            ),
        },
        "fr": {
            "pivot": Vector((0.89, -0.78, 0.75)),
            "axis": Vector((0.0, 0.0, -1.0)),  # (-Z) x (0,+1,0) = (+X, 0, 0) outward on +X flank
            "angle_deg": 23.0,
            "match": lambda mn, mx, mname: (
                (mname == "Carroceria" and mn.x > 0.60 and mx.x > 0.70 and -0.85 < mn.y and mx.y < 0.36 and mn.z > 0.32) or
                (mname == "Cristales" and mn.x > 0.58 and -0.75 < mn.y and mx.y < 0.38) or
                (mname == "Postes" and mn.x > 0.58 and -0.82 < mn.y and mx.y < 0.40 and mn.z > 0.95) or
                (mname == "polySurface638" and mn.x > 0.80 and -0.80 < mn.y and mx.y < 0.30 and mn.z > 0.28) or
                (mname == "Espejos" and mn.x > 0.75)
            ),
        },
        "rl": {
            "pivot": Vector((-0.90, 0.31, 0.78)),
            "axis": Vector((0.0, 0.0, 1.0)),
            "angle_deg": 23.0,
            "match": lambda mn, mx, mname: (
                (mname == "Carroceria" and mn.x < -0.65 and 0.24 < mn.y and mx.y < 1.48 and mn.z > 0.40) or
                (mname == "Cristales" and mn.x < -0.58 and 0.38 < mn.y and mx.y < 1.25) or
                (mname == "Postes" and mn.x < -0.58 and 0.34 < mn.y and mx.y < 1.22 and mn.z > 1.05) or
                (mname == "polySurface638" and mn.x < -0.80 and 0.24 < mn.y and mx.y < 1.12 and mn.z > 0.31)
            ),
        },
        "rr": {
            "pivot": Vector((0.90, 0.31, 0.78)),
            "axis": Vector((0.0, 0.0, -1.0)),
            "angle_deg": 23.0,
            "match": lambda mn, mx, mname: (
                (mname == "Carroceria" and mn.x > 0.65 and 0.24 < mn.y and mx.y < 1.48 and mn.z > 0.40) or
                (mname == "Cristales" and mn.x > 0.58 and 0.38 < mn.y and mx.y < 1.25) or
                (mname == "Postes" and mn.x > 0.58 and 0.34 < mn.y and mx.y < 1.22 and mn.z > 1.05) or
                (mname == "polySurface638" and mn.x > 0.80 and 0.24 < mn.y and mx.y < 1.12 and mn.z > 0.31)
            ),
        },
        "bonnet": {
            "pivot": Vector((0.0, -1.07, 1.07)),
            "axis": Vector((-1.0, 0.0, 0.0)),  # (-X) x (0,-1,0) = (0,0,+Z) lift nose edge
            "angle_deg": 24.0,
            "match": lambda mn, mx, mname: (
                mname == "Carroceria" and abs(mn.x + mx.x) < 0.20 and mn.y < -1.80 and mx.y > -1.25 and mn.z > 0.72
            ),
        },
        "boot": {
            "pivot": Vector((0.0, 1.44, 1.46)),
            "axis": Vector((1.0, 0.0, 0.0)),   # (+X) x (0,+0.6,-0.7) = lift tailgate
            "angle_deg": 24.0,
            "match": lambda mn, mx, mname: (
                (mname == "Carroceria" and abs(mn.x + mx.x) < 0.25 and mn.y > 1.95 and mn.z > 0.68) or
                (mname == "Carroceria" and mn.y > 1.40 and mn.z > 1.35) or
                (mname == "Cristales" and mn.y > 1.50) or
                (mname == "BlackVidrio" and mn.y > 1.50) or
                (mname == "Techo" and mn.y > 1.38) or
                (mname == "polySurface708") or
                (mname == "Placa1") or
                (mname == "pasted__polySurface29") or
                (mname == "Limpia_parabrizas" and mn.y > 1.40) or
                (mname == "MG_Electric") or
                (mname == "logs" and mn.y > 1.0)
            ),
        },
    }

    pivots = {}
    for cid, cinfo in closures_cfg.items():
        piv = bpy.data.objects.new(f"ClosurePivot_{cid}", None)
        piv.location = cinfo["pivot"]
        piv.rotation_mode = "AXIS_ANGLE"
        piv.rotation_axis_angle = (0.0, cinfo["axis"].x, cinfo["axis"].y, cinfo["axis"].z)
        bpy.context.collection.objects.link(piv)
        pivots[cid] = (piv, cinfo)
    bpy.context.view_layer.update()

    target_meshes = (
        "Carroceria", "Cristales", "Postes", "polySurface638", "Espejos",
        "BlackVidrio", "Techo", "polySurface708", "Placa1", "pasted__polySurface29",
        "Limpia_parabrizas", "MG_Electric", "logs",
    )

    for mname in target_meshes:
        obj = bpy.data.objects.get(mname)
        if not obj or obj.type != "MESH":
            continue
        mw = obj.matrix_world.copy()
        bm_src = bmesh.new()
        bm_src.from_mesh(obj.data)
        bm_src.verts.ensure_lookup_table()
        bm_src.faces.ensure_lookup_table()

        vis = set()
        face_bucket = {}
        for v in bm_src.verts:
            if v.index in vis:
                continue
            st = [v]
            comp_v = []
            vis.add(v.index)
            while st:
                cur = st.pop()
                comp_v.append(cur)
                for e in cur.link_edges:
                    nb = e.other_vert(cur)
                    if nb.index not in vis:
                        vis.add(nb.index)
                        st.append(nb)
            pts = [mw @ c.co for c in comp_v]
            mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
            mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
            assigned = "fixed"
            for cid, cinfo in closures_cfg.items():
                if cinfo["match"](mn, mx, mname):
                    assigned = cid
                    break
            for cv in comp_v:
                for f in cv.link_faces:
                    face_bucket[f.index] = assigned

        assigned_groups = set(face_bucket.values())
        if assigned_groups == {"fixed"}:
            bm_src.free()
            continue

        for grp in assigned_groups:
            if grp == "fixed":
                continue
            bm_c = bm_src.copy()
            bm_c.faces.ensure_lookup_table()
            del_faces = [f for f in bm_c.faces if face_bucket.get(f.index, "fixed") != grp]
            bmesh.ops.delete(bm_c, geom=del_faces, context="FACES")
            orphan = [v for v in bm_c.verts if not v.link_faces]
            if orphan:
                bmesh.ops.delete(bm_c, geom=orphan, context="VERTS")

            piv, cinfo = pivots[grp]
            # Bake vertex coordinates directly into pivot-local normalized space so matrix_local = Identity!
            to_piv_local = Matrix.Translation(-cinfo["pivot"]) @ mw
            bmesh.ops.transform(bm_c, matrix=to_piv_local, verts=bm_c.verts)

            mesh_c = bpy.data.meshes.new(f"{mname}_closure_{grp}")
            bm_c.to_mesh(mesh_c)
            bm_c.free()
            new_obj = bpy.data.objects.new(f"{mname}_closure_{grp}", mesh_c)
            for m in obj.data.materials:
                new_obj.data.materials.append(m)
            bpy.context.collection.objects.link(new_obj)
            new_obj.parent = piv
            new_obj.matrix_parent_inverse = Matrix.Identity(4)
            new_obj.matrix_local = Matrix.Identity(4)

        del_orig = [f for f in bm_src.faces if face_bucket.get(f.index, "fixed") != "fixed"]
        if del_orig:
            bmesh.ops.delete(bm_src, geom=del_orig, context="FACES")
            orphan = [v for v in bm_src.verts if not v.link_faces]
            if orphan:
                bmesh.ops.delete(bm_src, geom=orphan, context="VERTS")
            bm_src.to_mesh(obj.data)
            obj.data.update()
        bm_src.free()

    bpy.context.view_layer.update()
    return pivots


def create_cabin_cutaway_visibility(hide_cutaway: bool, clip_z: float, cabin_light=None, interior_mat_saved=None):
    """Hide roof/glass/headliner during Cabin cutaway, mirror interior to RHD native (screen-right), and boost readability."""
    for name in ("Techo", "Cristales", "BlackVidrio"):
        obj = bpy.data.objects.get(name)
        if obj:
            obj.hide_render = hide_cutaway
    for obj in bpy.data.objects:
        if any(obj.name.startswith(p) for p in ("Techo_closure_", "Cristales_closure_", "BlackVidrio_closure_")):
            obj.hide_render = hide_cutaway

    if cabin_light:
        cabin_light.hide_render = not hide_cutaway

    # Boost dark seat shader legibility during overhead cabin shot, restore otherwise
    seat_mat = bpy.data.materials.get("blinn2")
    p_seat = next((n for n in seat_mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None) if (seat_mat and seat_mat.use_nodes) else None
    if p_seat is not None:
        if hide_cutaway:
            if "base" not in interior_mat_saved:
                interior_mat_saved["base"] = tuple(p_seat.inputs["Base Color"].default_value)
                interior_mat_saved["rough"] = p_seat.inputs["Roughness"].default_value
            p_seat.inputs["Base Color"].default_value = (0.048, 0.052, 0.062, 1.0)
            p_seat.inputs["Roughness"].default_value = 0.56
        elif "base" in interior_mat_saved:
            p_seat.inputs["Base Color"].default_value = interior_mat_saved["base"]
            p_seat.inputs["Roughness"].default_value = interior_mat_saved["rough"]

    asientos = bpy.data.objects.get("asientos")
    if asientos and hide_cutaway:
        dup = bpy.data.objects.get("asientos_cabin_cutaway")
        if not dup:
            mw = asientos.matrix_world.copy()
            bm = bmesh.new()
            bm.from_mesh(asientos.data)
            bm.verts.ensure_lookup_table()
            bm.faces.ensure_lookup_table()
            del_faces = []
            for f in bm.faces:
                avg_z = sum((mw @ v.co).z for v in f.verts) / len(f.verts)
                if avg_z > clip_z:
                    del_faces.append(f)
            if del_faces:
                bmesh.ops.delete(bm, geom=del_faces, context="FACES")
            orphan = [v for v in bm.verts if not v.link_faces]
            if orphan:
                bmesh.ops.delete(bm, geom=orphan, context="VERTS")
            # Put into world space, mirror across X=0 so LHD raw model (+X steering) becomes RHD (-X -> screen-RIGHT)
            bmesh.ops.transform(bm, matrix=mw, verts=bm.verts)
            bmesh.ops.scale(bm, vec=(-1.0, 1.0, 1.0), verts=bm.verts)
            bmesh.ops.reverse_faces(bm, faces=bm.faces)
            mesh = bpy.data.meshes.new("asientos_cabin_cutaway")
            bm.to_mesh(mesh)
            bm.free()
            dup = bpy.data.objects.new("asientos_cabin_cutaway", mesh)
            for m in asientos.data.materials:
                dup.data.materials.append(m)
            bpy.context.collection.objects.link(dup)
        dup.hide_render = False
        asientos.hide_render = True
    else:
        if asientos:
            asientos.hide_render = False
        dup = bpy.data.objects.get("asientos_cabin_cutaway")
        if dup:
            dup.hide_render = True


def setup_compositor_bg(glare_enabled: bool = True, glare_mix: float = -0.65, glare_threshold: float = 2.4):
    scene = bpy.context.scene
    scene.use_nodes = True
    nt = scene.node_tree
    nt.nodes.clear()
    rl = nt.nodes.new("CompositorNodeRLayers")
    comp = nt.nodes.new("CompositorNodeComposite")
    if glare_enabled:
        glare = nt.nodes.new("CompositorNodeGlare")
        glare.glare_type = "FOG_GLOW"
        glare.quality = "HIGH"
        glare.threshold = glare_threshold
        glare.size = 7
        glare.mix = glare_mix
        nt.links.new(rl.outputs["Image"], glare.inputs["Image"])
        nt.links.new(glare.outputs["Image"], comp.inputs["Image"])
    else:
        nt.links.new(rl.outputs["Image"], comp.inputs["Image"])


def make_black_holdout_mat():
    m = bpy.data.materials.get("V3_BlackHoldout")
    if m:
        return m
    m = bpy.data.materials.new("V3_BlackHoldout")
    m.use_nodes = True
    nt = m.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    p = nt.nodes.new("ShaderNodeBsdfDiffuse")
    p.inputs["Color"].default_value = (0.0, 0.0, 0.0, 1.0)
    nt.links.new(p.outputs["BSDF"], out.inputs["Surface"])
    return m


def make_emissive_mask_mat(name: str, color_rgba, strength: float, x_side: str = "all"):
    """Emissive material (optionally side-gated in world X for L/R indicators) over pure black."""
    m = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    m.use_nodes = True
    nt = m.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    em = nt.nodes.new("ShaderNodeEmission")
    em.inputs["Color"].default_value = color_rgba
    em.inputs["Strength"].default_value = strength
    if x_side == "all":
        nt.links.new(em.outputs["Emission"], out.inputs["Surface"])
    else:
        geo = nt.nodes.new("ShaderNodeNewGeometry")
        sep = nt.nodes.new("ShaderNodeSeparateXYZ")
        cmp_n = nt.nodes.new("ShaderNodeMath")
        if x_side == "pos":
            cmp_n.operation = "GREATER_THAN"
            cmp_n.inputs[1].default_value = 0.50
        else:
            cmp_n.operation = "LESS_THAN"
            cmp_n.inputs[1].default_value = -0.50
        black = nt.nodes.new("ShaderNodeBsdfDiffuse")
        black.inputs["Color"].default_value = (0.0, 0.0, 0.0, 1.0)
        mix = nt.nodes.new("ShaderNodeMixShader")
        nt.links.new(geo.outputs["Position"], sep.inputs["Vector"])
        nt.links.new(sep.outputs["X"], cmp_n.inputs[0])
        nt.links.new(cmp_n.outputs["Value"], mix.inputs["Fac"])
        nt.links.new(black.outputs["BSDF"], mix.inputs[1])
        nt.links.new(em.outputs["Emission"], mix.inputs[2])
        nt.links.new(mix.outputs["Shader"], out.inputs["Surface"])
    return m


def render_driving_glow_passes(scene, cam_obj, wheel_objs, out_dir: Path, theme_key: str):
    """Render additive PorterDuff.ADD light glows against pure black background (body acts as opaque black occluder)."""
    set_wheel_visibility(wheel_objs, {"FL", "FR", "RL", "RR"})
    floor = bpy.data.objects.get("StudioFloor")
    if floor:
        floor.hide_render = True

    # Pure black temporary world background + suppress lights
    prev_world = scene.world
    tmp_world = bpy.data.worlds.new("V3_BlackWorld")
    tmp_world.use_nodes = True
    wt = tmp_world.node_tree
    wt.nodes.clear()
    w_out = wt.nodes.new("ShaderNodeOutputWorld")
    w_bg = wt.nodes.new("ShaderNodeBackground")
    w_bg.inputs["Color"].default_value = (0.0, 0.0, 0.0, 1.0)
    w_bg.inputs["Strength"].default_value = 0.0
    wt.links.new(w_bg.outputs["Background"], w_out.inputs["Surface"])
    scene.world = tmp_world

    # Save light hide states and object materials
    saved_lights = {o.name: o.hide_render for o in bpy.data.objects if o.type == "LIGHT"}
    for o in bpy.data.objects:
        if o.type == "LIGHT":
            o.hide_render = True

    # Override every mesh material except glass lenses (use pure Transparent on lenses so grazing rays don't bounce black)
    hold_black = make_black_holdout_mat()
    pure_trans = bpy.data.materials.get("V3_PureTrans") or bpy.data.materials.new("V3_PureTrans")
    pure_trans.use_nodes = True
    pt = pure_trans.node_tree
    pt.nodes.clear()
    pt_out = pt.nodes.new("ShaderNodeOutputMaterial")
    pt_tr = pt.nodes.new("ShaderNodeBsdfTransparent")
    pt_tr.inputs["Color"].default_value = (1.0, 1.0, 1.0, 1.0)
    pt.links.new(pt_tr.outputs["BSDF"], pt_out.inputs["Surface"])

    saved_mats = {}
    lens_names = {"blinn11", "phong5", "windowglass"}
    for o in bpy.data.objects:
        if o.type == "MESH":
            saved_mats[o.name] = list(o.data.materials)
            new_mats = []
            for m in o.data.materials:
                if m and m.name in lens_names:
                    new_mats.append(pure_trans)
                else:
                    new_mats.append(hold_black)
            if o.data.materials:
                o.data.materials.clear()
                for nm in new_mats:
                    o.data.materials.append(nm)
            else:
                o.data.materials.append(hold_black)

    # Hide coincident outer housing 'calaveras' & 'faros' so 'calaveras_prendidas' & 'faros_prendidos' aren't Z-occluded
    coincident_housing = {}
    for hname in ("calaveras", "faros"):
        ho = bpy.data.objects.get(hname)
        if ho:
            coincident_housing[hname] = ho.hide_render
            ho.hide_render = True

    # Use strong fog glow so haloes blossom naturally
    setup_compositor_bg(glare_enabled=True, glare_mix=-0.25, glare_threshold=0.8)
    scene.render.film_transparent = False
    prev_samples = scene.cycles.samples
    scene.cycles.samples = 16

    glow_specs = {
        "headlight": (["faros_prendidos"], make_emissive_mask_mat("GlowHead", (0.88, 0.95, 1.0, 1.0), 18.0)),
        "taillight": (["calaveras_prendidas"], make_emissive_mask_mat("GlowTail", (1.0, 0.04, 0.03, 1.0), 6.5)),
        "brake": (
            ["calaveras_prendidas", "pasted__pasted__polySurface743", "pasted__pasted__polySurface743.001"],
            make_emissive_mask_mat("GlowBrake", (1.0, 0.03, 0.02, 1.0), 18.0),
        ),
        "turn_l": (
            ["faros_prendidos", "calaveras_prendidas", "pasted__pasted__polySurface743"],
            make_emissive_mask_mat("GlowTurnL", (1.0, 0.44, 0.0, 1.0), 18.0, x_side="pos"),
        ),
        "turn_r": (
            ["faros_prendidos", "calaveras_prendidas", "pasted__pasted__polySurface743.001"],
            make_emissive_mask_mat("GlowTurnR", (1.0, 0.44, 0.0, 1.0), 18.0, x_side="neg"),
        ),
    }

    for gkey, (mesh_names, gmat) in glow_specs.items():
        for mname in mesh_names:
            mo = bpy.data.objects.get(mname)
            if mo and mo.type == "MESH":
                mo.data.materials.clear()
                mo.data.materials.append(gmat)
        scene.render.filepath = str(out_dir / f"drive_glow_{gkey}_{theme_key}.png")
        bpy.ops.render.render(write_still=True)
        for mname in mesh_names:
            mo = bpy.data.objects.get(mname)
            if mo and mo.type == "MESH":
                mo.data.materials.clear()
                mo.data.materials.append(hold_black)

    # Restore materials, floor, lights, samples
    for hname, hprev in coincident_housing.items():
        ho = bpy.data.objects.get(hname)
        if ho:
            ho.hide_render = hprev
    for oname, mats in saved_mats.items():
        o = bpy.data.objects.get(oname)
        if o and o.type == "MESH":
            o.data.materials.clear()
            for m in mats:
                o.data.materials.append(m)
    for lname, h in saved_lights.items():
        lo = bpy.data.objects.get(lname)
        if lo:
            lo.hide_render = h
    if floor:
        floor.hide_render = False
    scene.world = prev_world
    bpy.data.worlds.remove(tmp_world)
    scene.cycles.samples = prev_samples
    setup_compositor_bg(glare_enabled=True)


def render_cabin_thermal_masks(scene, cam_obj, out_dir: Path, res_w: int, res_h: int):
    """Render 5 theme-independent soft thermal glow masks aligned to exact Cabin ortho cutaway."""
    # Create clean emission overlay meshes in RHD world coordinates (X < 0 = driver RIGHT, X > 0 = passenger LEFT)
    prev_hidden = {o.name: o.hide_render for o in bpy.data.objects if o.type in ("MESH", "LIGHT")}
    for o in bpy.data.objects:
        if o.type in ("MESH", "LIGHT"):
            o.hide_render = True

    def create_glow_plane(name, loc, scale, mat):
        bpy.ops.mesh.primitive_plane_add(size=1.0, location=loc)
        p = bpy.context.active_object
        p.name = name
        p.scale = scale
        p.data.materials.append(mat)
        return p

    def make_radial_glow_mat(name, color_rgba=(1.0, 1.0, 1.0, 1.0), edge_power=2.2):
        m = bpy.data.materials.new(name)
        m.use_nodes = True
        nt = m.node_tree
        nt.nodes.clear()
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        mix = nt.nodes.new("ShaderNodeMixShader")
        tr = nt.nodes.new("ShaderNodeBsdfTransparent")
        em = nt.nodes.new("ShaderNodeEmission")
        em.inputs["Color"].default_value = color_rgba
        em.inputs["Strength"].default_value = 1.4
        tc = nt.nodes.new("ShaderNodeTexCoord")
        grad = nt.nodes.new("ShaderNodeTexGradient")
        grad.gradient_type = "QUADRATIC_SPHERE"
        mp = nt.nodes.new("ShaderNodeMapping")
        mp.inputs["Location"].default_value = (-1.0, -1.0, 0.0)
        mp.inputs["Scale"].default_value = (2.0, 2.0, 1.0)
        pw = nt.nodes.new("ShaderNodeMath")
        pw.operation = "POWER"
        pw.inputs[1].default_value = edge_power
        nt.links.new(tc.outputs["UV"], mp.inputs["Vector"])
        nt.links.new(mp.outputs["Vector"], grad.inputs["Vector"])
        nt.links.new(grad.outputs["Fac"], pw.inputs[0])
        nt.links.new(pw.outputs["Value"], mix.inputs["Fac"])
        nt.links.new(tr.outputs["BSDF"], mix.inputs[1])
        nt.links.new(em.outputs["Emission"], mix.inputs[2])
        nt.links.new(mix.outputs["Shader"], out.inputs["Surface"])
        return m

    temp_objs = []
    # 1. Defrost front windshield strip
    m_defrost = make_radial_glow_mat("MaskDefrost", (1.0, 1.0, 1.0, 1.0), 1.8)
    temp_objs.append(("defrost_front", [create_glow_plane("G_Defrost", (0.0, -0.92, 1.25), (1.16, 0.36, 1.0), m_defrost)]))
    # 2. Driver seat cushion + backrest (RHD -> X = -0.36)
    m_sdrv = make_radial_glow_mat("MaskSDrv", (1.0, 0.48, 0.10, 1.0), 1.7)
    temp_objs.append(("seat_drv", [create_glow_plane("G_SeatDrv", (-0.36, 0.16, 1.25), (0.50, 0.68, 1.0), m_sdrv)]))
    # 3. Passenger seat cushion + backrest (RHD -> X = +0.36)
    m_spas = make_radial_glow_mat("MaskSPas", (1.0, 0.48, 0.10, 1.0), 1.7)
    temp_objs.append(("seat_pas", [create_glow_plane("G_SeatPas", (0.36, 0.16, 1.25), (0.50, 0.68, 1.0), m_spas)]))
    # 4. Heated steering wheel ring (RHD -> X = -0.38, Y = -0.56)
    m_wheel = bpy.data.materials.new("MaskWheel")
    m_wheel.use_nodes = True
    ntw = m_wheel.node_tree
    ntw.nodes.clear()
    outw = ntw.nodes.new("ShaderNodeOutputMaterial")
    mixw = ntw.nodes.new("ShaderNodeMixShader")
    trw = ntw.nodes.new("ShaderNodeBsdfTransparent")
    emw = ntw.nodes.new("ShaderNodeEmission")
    emw.inputs["Color"].default_value = (1.0, 0.56, 0.12, 1.0)
    emw.inputs["Strength"].default_value = 1.8
    lww = ntw.nodes.new("ShaderNodeLayerWeight")
    lww.inputs["Blend"].default_value = 0.55
    invw = ntw.nodes.new("ShaderNodeMath")
    invw.operation = "SUBTRACT"
    invw.inputs[0].default_value = 1.0
    ntw.links.new(lww.outputs["Fresnel"], invw.inputs[1])
    ntw.links.new(invw.outputs["Value"], mixw.inputs["Fac"])
    ntw.links.new(trw.outputs["BSDF"], mixw.inputs[1])
    ntw.links.new(emw.outputs["Emission"], mixw.inputs[2])
    ntw.links.new(mixw.outputs["Shader"], outw.inputs["Surface"])
    bpy.ops.mesh.primitive_torus_add(
        location=(-0.38, -0.56, 1.25), major_radius=0.18, minor_radius=0.055,
        major_segments=36, minor_segments=12,
    )
    tor = bpy.context.active_object
    tor.name = "G_WheelHeat"
    tor.data.materials.append(m_wheel)
    temp_objs.append(("wheel", [tor]))
    # 5. General zone airflow haze across front dash vents & cabin
    m_zone = make_radial_glow_mat("MaskZone", (1.0, 1.0, 1.0, 1.0), 1.6)
    temp_objs.append(("zone_air", [create_glow_plane("G_ZoneAir", (0.0, -0.15, 1.25), (1.30, 1.28, 1.0), m_zone)]))

    for _, objs in temp_objs:
        for o in objs:
            o.hide_render = True

    scene.render.film_transparent = True
    setup_compositor_bg(glare_enabled=False)
    prev_samples = scene.cycles.samples
    scene.cycles.samples = 12
    scene.render.resolution_x, scene.render.resolution_y = res_w, res_h

    for mask_key, objs in temp_objs:
        for o in objs:
            o.hide_render = False
        scene.render.filepath = str(out_dir / f"cabin_glow_{mask_key}.png")
        bpy.ops.render.render(write_still=True)
        for o in objs:
            o.hide_render = True

    for _, objs in temp_objs:
        for o in objs:
            bpy.data.objects.remove(o, do_unlink=True)
    for name, h in prev_hidden.items():
        o = bpy.data.objects.get(name)
        if o:
            o.hide_render = h
    scene.cycles.samples = prev_samples
    setup_compositor_bg(glare_enabled=True)


def render_parked_xray_overlays(scene, wheel_centers, out_dir: Path, res_w: int, res_h: int):
    """Render cyan skateboard HV battery pack & 4x TPMS corner tyre haloes from exact Parked camera."""
    prev_hidden = {o.name: o.hide_render for o in bpy.data.objects if o.type in ("MESH", "LIGHT")}
    for o in bpy.data.objects:
        if o.type in ("MESH", "LIGHT"):
            o.hide_render = True

    def make_xray_mat(name, col=(0.0, 0.88, 1.0, 1.0), strength=2.6):
        m = bpy.data.materials.new(name)
        m.use_nodes = True
        nt = m.node_tree
        nt.nodes.clear()
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        mix = nt.nodes.new("ShaderNodeMixShader")
        tr = nt.nodes.new("ShaderNodeBsdfTransparent")
        em = nt.nodes.new("ShaderNodeEmission")
        em.inputs["Color"].default_value = col
        em.inputs["Strength"].default_value = strength
        lw = nt.nodes.new("ShaderNodeLayerWeight")
        lw.inputs["Blend"].default_value = 0.45
        add_n = nt.nodes.new("ShaderNodeMath")
        add_n.operation = "ADD"
        add_n.inputs[1].default_value = 0.08
        nt.links.new(lw.outputs["Fresnel"], add_n.inputs[0])
        nt.links.new(add_n.outputs["Value"], mix.inputs["Fac"])
        nt.links.new(tr.outputs["BSDF"], mix.inputs[1])
        nt.links.new(em.outputs["Emission"], mix.inputs[2])
        nt.links.new(mix.outputs["Shader"], out.inputs["Surface"])
        return m

    m_pack = make_xray_mat("XRayBattery", (0.0, 0.42, 0.88, 1.0), 0.72)
    m_cell = make_xray_mat("XRayCellRib", (0.0, 0.85, 1.0, 1.0), 1.05)
    m_tpms = make_xray_mat("XRayTPMS", (0.0, 0.78, 1.0, 1.0), 1.05)

    pack_objs = []
    # Outer skateboard HV tray under cabin floor
    bpy.ops.mesh.primitive_cube_add(size=1.0, location=(0.0, 0.08, 0.24))
    tray = bpy.context.active_object
    tray.name = "XRay_Tray"
    tray.scale = (1.30, 1.96, 0.09)
    tray.data.materials.append(m_pack)
    pack_objs.append(tray)
    # 6 internal battery cell modules glowing brighter inside the tray
    for row in range(6):
        ry = -0.72 + row * 0.32
        bpy.ops.mesh.primitive_cube_add(size=1.0, location=(0.0, ry, 0.255))
        cell = bpy.context.active_object
        cell.name = f"XRay_Cell_{row}"
        cell.scale = (1.16, 0.22, 0.075)
        cell.data.materials.append(m_cell)
        pack_objs.append(cell)

    tpms_objs = {}
    for q, ctr in wheel_centers.items():
        bpy.ops.mesh.primitive_torus_add(
            location=(ctr.x, ctr.y, ctr.z),
            rotation=(0.0, math.radians(90.0), 0.0),
            major_radius=0.29, minor_radius=0.042,
            major_segments=40, minor_segments=14,
        )
        t = bpy.context.active_object
        t.name = f"XRay_TPMS_{q}"
        t.data.materials.append(m_tpms)
        t.hide_render = True
        tpms_objs[q] = t

    scene.render.film_transparent = True
    scene.render.resolution_x, scene.render.resolution_y = res_w, res_h
    prev_samples = scene.cycles.samples
    scene.cycles.samples = 16
    setup_compositor_bg(glare_enabled=True, glare_mix=-0.35, glare_threshold=0.9)

    scene.render.filepath = str(out_dir / "parked_xray_battery.png")
    bpy.ops.render.render(write_still=True)
    for o in pack_objs:
        o.hide_render = True

    for q, t in tpms_objs.items():
        t.hide_render = False
        scene.render.filepath = str(out_dir / f"parked_xray_tpms_{q.lower()}.png")
        bpy.ops.render.render(write_still=True)
        t.hide_render = True

    for o in pack_objs + list(tpms_objs.values()):
        bpy.data.objects.remove(o, do_unlink=True)
    for name, h in prev_hidden.items():
        o = bpy.data.objects.get(name)
        if o:
            o.hide_render = h
    scene.cycles.samples = prev_samples
    setup_compositor_bg(glare_enabled=True)


def render_isolated_wheel_sprites(scene, cam_obj, wheel_objs, centers, tire_radius_m: float,
                                  out_dir: Path, theme_key: str, size_px: int, prefix: str,
                                  blur_deg: float = 0.0):
    prev_hide = {}
    for o in bpy.data.objects:
        if o.type in ("MESH", "LIGHT"):
            prev_hide[o.name] = o.hide_render
            if o.type == "MESH":
                o.hide_render = True
    for o in wheel_objs["FL"]:
        o.hide_render = False
        o.visible_camera = True
        o.visible_diffuse = True
        o.visible_glossy = True
        o.visible_transmission = True
        o.visible_shadow = True

    floor = bpy.data.objects.get("StudioFloor")
    if floor:
        floor.hide_render = True

    c = centers["FL"]
    prev_res = (scene.render.resolution_x, scene.render.resolution_y)
    scene.render.resolution_x = size_px
    scene.render.resolution_y = size_px
    scene.render.film_transparent = True
    setup_camera_look(
        cam_obj,
        cam_pos=Vector((c.x - 2.5, c.y, c.z)),
        tgt_pos=c,
        ortho_scale=tire_radius_m * 2.08,
        up_vec=Vector((0.0, 0.0, 1.0)),
    )

    scene.render.use_motion_blur = False
    scene.render.filepath = str(out_dir / f"{prefix}_spin_{size_px}_{theme_key}.png")
    bpy.ops.render.render(write_still=True)

    if blur_deg > 0.0:
        piv = bpy.data.objects.new("WheelSpinPivot", None)
        piv.location = c
        bpy.context.collection.objects.link(piv)
        orig_parents = {}
        for o in wheel_objs["FL"]:
            orig_parents[o.name] = (o.parent, o.matrix_world.copy())
            o.parent = piv
            o.matrix_world = orig_parents[o.name][1]
        piv.rotation_mode = "XYZ"
        piv.rotation_euler = (0.0, 0.0, 0.0)
        piv.keyframe_insert(data_path="rotation_euler", frame=1)
        piv.rotation_euler = (math.radians(blur_deg), 0.0, 0.0)
        piv.keyframe_insert(data_path="rotation_euler", frame=2)
        scene.frame_set(1)
        scene.render.use_motion_blur = True
        scene.render.motion_blur_shutter = 0.85
        scene.render.filepath = str(out_dir / f"{prefix}_blur_{size_px}_{theme_key}.png")
        bpy.ops.render.render(write_still=True)
        scene.render.use_motion_blur = False
        for o in wheel_objs["FL"]:
            o.parent = orig_parents[o.name][0]
            o.matrix_world = orig_parents[o.name][1]
        bpy.data.objects.remove(piv, do_unlink=True)

    scene.render.resolution_x, scene.render.resolution_y = prev_res
    for name, was_hidden in prev_hide.items():
        obj = bpy.data.objects.get(name)
        if obj:
            obj.hide_render = was_hidden


def build_draft_contact_sheet(images_with_labels, out_path: Path):
    cols = 2
    rows = (len(images_with_labels) + 1) // 2
    cw, ch = 960, 360
    sheet = bpy.data.images.new("V3DraftSheet", width=cw * cols, height=ch * rows, alpha=True)
    buf = [0.05] * (cw * cols * ch * rows * 4)
    for idx, img_path in enumerate(images_with_labels):
        if not img_path.exists():
            continue
        im = bpy.data.images.load(str(img_path), check_existing=False)
        px = list(im.pixels[:])
        col = idx % cols
        row = rows - 1 - (idx // cols)
        ox = col * cw
        oy = row * ch
        for y in range(min(ch, im.size[1])):
            src_row = y * im.size[0] * 4
            dst_row = ((oy + y) * (cw * cols) + ox) * 4
            row_len = min(cw, im.size[0]) * 4
            buf[dst_row:dst_row + row_len] = px[src_row:src_row + row_len]
        bpy.data.images.remove(im)
    sheet.pixels.foreach_set(buf)
    sheet.filepath_raw = str(out_path)
    sheet.file_format = "PNG"
    sheet.save()
    bpy.data.images.remove(sheet)
    print(f"DRAFT_SHEET={out_path}", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--draft", action="store_true")
    parser.add_argument("--only", choices=["driving", "cruising", "cabin", "parked", "wheels", "xray"])
    parser.add_argument("--paint", default="volcano_orange_nfz", choices=list(sb.PAINTS.keys()))
    parser.add_argument("--theme", default="both", choices=["dark", "light", "both"])
    parser.add_argument("--out-dir", type=Path, default=Path("tools/mg4-cinema/frames_v3"))
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else [])

    cfg = load_config()
    repo_root = Path.cwd()
    glb_path = repo_root / "tools" / "mg4-cinema" / "assets" / "mg-mg4" / "source" / "m_mg4.glb"
    out_dir = (args.out_dir if args.out_dir.is_absolute() else (repo_root / args.out_dir)).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    res_w, res_h = cfg["draft_resolution"] if args.draft else cfg["resolution"]
    samples = cfg["draft_samples"] if args.draft else cfg["final_samples"]
    themes = ["dark", "light"] if args.theme == "both" else [args.theme]
    views = [args.only] if args.only else ["driving", "cruising", "cabin", "parked", "wheels"]
    if args.only == "xray":
        themes = [themes[0]]

    manifest_raw = {
        "version": cfg["version"],
        "paint": args.paint,
        "resolution": [res_w, res_h],
        "tire_radius_m": cfg["tire_radius_m"],
        "driving": {},
        "cruising": {},
        "cabin": {"native_drive": "rhd"},
        "parked": {},
    }
    draft_paths = []
    cabin_masks_rendered = False

    for theme_key in themes:
        is_light = sb.THEMES[theme_key]["is_light"]
        sb.clear_scene()
        sb.setup_render(engine="CYCLES", samples=samples, fps=30)
        scene = bpy.context.scene
        scene.render.resolution_x = res_w
        scene.render.resolution_y = res_h
        scene.render.film_transparent = False

        sb.import_and_normalize_mg4(glb_path)
        sb.upgrade_car_materials(is_light)
        polish_paint_for_v3(args.paint)
        sb.build_studio_environment(theme_key, repo_root)
        backing_block = build_interior_backing_shell()
        cabin_light = build_cabin_top_light(is_light)
        interior_mat_saved = {}
        wheel_objs, wheel_centers = split_wheels_and_brakes()
        pivots = split_closures_for_parked()
        setup_compositor_bg(glare_enabled=True)

        cam_data = bpy.data.cameras.new("V3Cam")
        cam_data.clip_start = 0.02
        cam_data.clip_end = 100.0
        cam_data.sensor_width = 36.0
        cam_obj = bpy.data.objects.new("V3Cam", cam_data)
        bpy.context.collection.objects.link(cam_obj)
        scene.camera = cam_obj

        # ── 1. DRIVING (Rear-3/4 chase) ──────────────────────────────────────
        if "driving" in views:
            dcfg = cfg["driving"]
            backing_block.hide_render = True
            create_cabin_cutaway_visibility(False, cfg["cabin"]["clip_roof_z"], cabin_light, interior_mat_saved)
            setup_camera_look(cam_obj, Vector(dcfg["cam_pos"]), Vector(dcfg["target"]), lens_mm=dcfg["lens_mm"])
            set_wheel_visibility(wheel_objs, {"FR", "RR"})
            scene.render.film_transparent = False
            out_p = out_dir / f"drive_body_{theme_key}.png"
            scene.render.filepath = str(out_p)
            bpy.ops.render.render(write_still=True)
            draft_paths.append(out_p)
            manifest_raw["driving"]["wheels"] = {
                "fl": wheel_basis_px(scene, cam_obj, wheel_centers["FL"], True, cfg["tire_radius_m"], res_w, res_h),
                "rl": wheel_basis_px(scene, cam_obj, wheel_centers["RL"], True, cfg["tire_radius_m"], res_w, res_h),
            }

            if not args.draft:
                render_driving_glow_passes(scene, cam_obj, wheel_objs, out_dir, theme_key)

        # ── 2. CRUISING WHEEL-ZOOM + 6-FRAME MICRO-DOLLY ────────────────────
        if "cruising" in views:
            ccfg = cfg["cruising_wheel"]
            dcfg = cfg["driving"]
            backing_block.hide_render = True
            create_cabin_cutaway_visibility(False, cfg["cabin"]["clip_roof_z"], cabin_light, interior_mat_saved)
            setup_camera_look(cam_obj, Vector(ccfg["cam_pos"]), Vector(ccfg["target"]), lens_mm=ccfg["lens_mm"])
            set_wheel_visibility(wheel_objs, {"FR", "RR", "RL"})
            scene.render.film_transparent = False
            out_p = out_dir / f"cruise_quarter_{theme_key}.png"
            scene.render.filepath = str(out_p)
            bpy.ops.render.render(write_still=True)
            draft_paths.append(out_p)
            manifest_raw["cruising"]["hero_wheel"] = wheel_basis_px(
                scene, cam_obj, wheel_centers["FL"], True, cfg["tire_radius_m"], res_w, res_h
            )

            if not args.draft:
                set_wheel_visibility(wheel_objs, {"FL", "FR", "RL", "RR"})
                dw, dh = ccfg["dolly_resolution"]
                scene.render.resolution_x, scene.render.resolution_y = dw, dh
                n_frames = ccfg["dolly_frames"]
                for i in range(1, n_frames + 1):
                    t = sb.smootherstep(i / float(n_frames + 1))
                    pos = Vector(dcfg["cam_pos"]).lerp(Vector(ccfg["cam_pos"]), t)
                    tgt = Vector(dcfg["target"]).lerp(Vector(ccfg["target"]), t)
                    lens = dcfg["lens_mm"] + (ccfg["lens_mm"] - dcfg["lens_mm"]) * t
                    setup_camera_look(cam_obj, pos, tgt, lens_mm=lens)
                    scene.render.filepath = str(out_dir / f"cruise_dolly_{i:02d}_{theme_key}.png")
                    bpy.ops.render.render(write_still=True)
                scene.render.resolution_x, scene.render.resolution_y = res_w, res_h

        # ── 3. CABIN / HVAC (Nose-UP Orthographic Top-Down RHD Native) ──────
        if "cabin" in views:
            kcfg = cfg["cabin"]
            backing_block.hide_render = True
            floor_obj = bpy.data.objects.get("StudioFloor")
            prev_floor_hide = floor_obj.hide_render if floor_obj else False
            if floor_obj and not is_light:
                # Avoid glossy overhead fill halo on dark floor; melt seamlessly into #0B0E14
                floor_obj.hide_render = True
            set_wheel_visibility(wheel_objs, {"FL", "FR", "RL", "RR"})
            create_cabin_cutaway_visibility(True, kcfg["clip_roof_z"], cabin_light, interior_mat_saved)
            setup_camera_look(
                cam_obj,
                Vector(kcfg["cam_pos"]),
                Vector(kcfg["target"]),
                lens_mm=kcfg.get("lens_mm"),
                ortho_scale=kcfg.get("ortho_scale"),
                up_vec=Vector(kcfg["up_axis"]),
            )
            scene.render.film_transparent = False
            out_p = out_dir / f"cabin_top_{theme_key}.png"
            scene.render.filepath = str(out_p)
            bpy.ops.render.render(write_still=True)
            draft_paths.append(out_p)
            manifest_raw["cabin"]["anchors"] = {
                "defrost_front": project_px(scene, cam_obj, Vector((0.0, -0.92, 1.05)), res_w, res_h)[:2],
                "screen": project_px(scene, cam_obj, Vector((0.0, -0.62, 1.06)), res_w, res_h)[:2],
                "wheel": project_px(scene, cam_obj, Vector((-0.38, -0.56, 1.05)), res_w, res_h)[:2],
                "seat_drv": project_px(scene, cam_obj, Vector((-0.36, 0.16, 0.90)), res_w, res_h)[:2],
                "seat_pas": project_px(scene, cam_obj, Vector((0.36, 0.16, 0.90)), res_w, res_h)[:2],
            }
            if not args.draft and not cabin_masks_rendered:
                render_cabin_thermal_masks(scene, cam_obj, out_dir, res_w, res_h)
                cabin_masks_rendered = True
            create_cabin_cutaway_visibility(False, kcfg["clip_roof_z"], cabin_light, interior_mat_saved)
            if floor_obj:
                floor_obj.hide_render = prev_floor_hide

        # ── 4. PARKED (Elevated 3/4 Perspective + Closures + X-Ray) ─────────
        if "xray" in views:
            pcfg = cfg["parked"]
            setup_camera_look(cam_obj, Vector(pcfg["cam_pos"]), Vector(pcfg["target"]), lens_mm=pcfg["lens_mm"])
            render_parked_xray_overlays(scene, wheel_centers, out_dir, res_w, res_h)

        if "parked" in views:
            pcfg = cfg["parked"]
            create_cabin_cutaway_visibility(False, cfg["cabin"]["clip_roof_z"], cabin_light, interior_mat_saved)
            backing_block.hide_render = False
            set_wheel_visibility(wheel_objs, {"FL", "FR", "RL", "RR"})
            setup_camera_look(cam_obj, Vector(pcfg["cam_pos"]), Vector(pcfg["target"]), lens_mm=pcfg["lens_mm"])
            scene.render.film_transparent = False
            out_p = out_dir / f"parked_base_{theme_key}.png"
            scene.render.filepath = str(out_p)
            bpy.ops.render.render(write_still=True)
            draft_paths.append(out_p)

            if args.draft:
                for cid in ("fl", "bonnet", "boot"):
                    piv, cinfo = pivots[cid]
                    piv.rotation_axis_angle = (
                        math.radians(cfg["hinge_angle_deg"]),
                        cinfo["axis"].x, cinfo["axis"].y, cinfo["axis"].z,
                    )
                bpy.context.view_layer.update()
                out_open = out_dir / f"parked_ajar_preview_{theme_key}.png"
                scene.render.filepath = str(out_open)
                bpy.ops.render.render(write_still=True)
                draft_paths.append(out_open)
                for cid in ("fl", "bonnet", "boot"):
                    piv, cinfo = pivots[cid]
                    piv.rotation_axis_angle = (0.0, cinfo["axis"].x, cinfo["axis"].y, cinfo["axis"].z)
            else:
                for cid, (piv, cinfo) in pivots.items():
                    piv.rotation_axis_angle = (
                        math.radians(cfg["hinge_angle_deg"]),
                        cinfo["axis"].x, cinfo["axis"].y, cinfo["axis"].z,
                    )
                    bpy.context.view_layer.update()
                    scene.render.filepath = str(out_dir / f"parked_open_{cid}_{theme_key}.png")
                    bpy.ops.render.render(write_still=True)
                    piv.rotation_axis_angle = (0.0, cinfo["axis"].x, cinfo["axis"].y, cinfo["axis"].z)
                if theme_key == themes[0]:
                    render_parked_xray_overlays(scene, wheel_centers, out_dir, res_w, res_h)
            backing_block.hide_render = True

        # ── 5. ISOLATED WHEEL SPRITES (256 + 512, sharp + motion blur) ──────
        if "wheels" in views and not args.draft:
            render_isolated_wheel_sprites(
                scene, cam_obj, wheel_objs, wheel_centers, cfg["tire_radius_m"],
                out_dir, theme_key, 256, "drive_wheel", blur_deg=cfg["driving"]["blur_shutter_deg"]
            )
            render_isolated_wheel_sprites(
                scene, cam_obj, wheel_objs, wheel_centers, cfg["tire_radius_m"],
                out_dir, theme_key, 512, "cruise_wheel_hero", blur_deg=cfg["driving"]["blur_shutter_deg"]
            )

    if not args.only:
        (out_dir / "manifest_raw.json").write_text(json.dumps(manifest_raw, indent=2), encoding="utf-8")

    if args.draft and draft_paths:
        sheet_out = repo_root / "branding" / "cinema" / "v3_draft_contact_sheet.png"
        build_draft_contact_sheet(draft_paths, sheet_out)

    print("V3_RENDER_DONE", flush=True)


if __name__ == "__main__":
    main()
