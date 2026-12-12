"""Build and render the deterministic 1920x720 MG4 EV studio cinema sequence.

Produces a 10.0s (300 frames @ 30fps) frame-identical animation across all 10
official MG4 paint finishes x 2 studio themes (Dark #0B0E14 / Light #F2F5FA).

Camera choreography & holds (300 frames @ 30fps):
  001-036 (1.2s): Wide ultra-wide 8:3 sweep -> centers on front bonnet
  037-063 (0.9s): HOLD 1 - Bonnet / Front (centered)
  064-093 (1.0s): Smooth low-arc orbit around front corner to side profile
  094-120 (0.9s): HOLD 2 - Side Profile (nose left)
  121-150 (1.0s): Dolly push directly through the side window -> RHD Cabin
  151-180 (1.0s): HOLD 3 - Cabin View Full Screen (RHD)
  181-204 (0.8s): Focus glide onto RHD steering wheel -> centered Wheel
  205-231 (0.9s): HOLD 4 - Steering Wheel Central
  232-270 (1.3s): Crane pull-up above roof -> 90-deg Bird's-Eye View
  271-300 (1.0s): HOLD 5 - Bird's-Eye View (top-down horizontal)
"""
import argparse
import math
import sys
from pathlib import Path

import bpy
from mathutils import Euler, Vector

# Exact 10 official MG4 EV paint finishes matched to the user's swatch board
PAINTS = {
    "dover_white_wsb": {
        "name": "Dover White", "code": "WSB", "hex": "#F3F3EE",
        "metallic": 0.02, "roughness": 0.14, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.0, "ior": 1.52,
    },
    "black_pearl_pbc": {
        "name": "Black Pearl Metallic", "code": "PBC", "hex": "#0B0D10",
        "metallic": 0.72, "roughness": 0.19, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.015, "ior": 1.54,
    },
    "sterling_silver_ssa": {
        "name": "Sterling Silver Metallic", "code": "SSA", "hex": "#C8CDD2",
        "metallic": 0.88, "roughness": 0.22, "coat": 1.0, "coat_rough": 0.04,
        "flake": 0.018, "ior": 1.54,
    },
    "camden_grey_pag": {
        "name": "Camden Grey Metallic", "code": "PAG", "hex": "#4E565B",
        "metallic": 0.78, "roughness": 0.22, "coat": 1.0, "coat_rough": 0.04,
        "flake": 0.016, "ior": 1.54,
    },
    "diamond_red_rsj": {
        "name": "Diamond Red Metallic", "code": "RSJ", "hex": "#7A0B14",
        "metallic": 0.72, "roughness": 0.20, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.016, "ior": 1.54,
    },
    "brixton_blue_jay": {
        "name": "Brixton Blue", "code": "JAY", "hex": "#0076C8",
        "metallic": 0.08, "roughness": 0.14, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.0, "ior": 1.52,
    },
    "volcano_orange_nfz": {
        "name": "Volcano Orange", "code": "NFZ", "hex": "#D84308",
        "metallic": 0.76, "roughness": 0.20, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.018, "ior": 1.54,
    },
    "hunter_green_gwh": {
        "name": "Hunter Green Satin", "code": "GWH", "hex": "#1B3022",
        "metallic": 0.35, "roughness": 0.44, "coat": 0.30, "coat_rough": 0.36,
        "flake": 0.008, "ior": 1.45,
    },
    "piccadilly_blue_jsh": {
        "name": "Piccadilly Blue Metallic", "code": "JSH", "hex": "#081F5C",
        "metallic": 0.80, "roughness": 0.19, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.016, "ior": 1.54,
    },
    "iris_cyan_gwq": {
        "name": "Iris Cyan Metallic", "code": "GWQ", "hex": "#0E8FA3",
        "metallic": 0.76, "roughness": 0.21, "coat": 1.0, "coat_rough": 0.03,
        "flake": 0.016, "ior": 1.54,
    },
}

THEMES = {
    "dark": {"bg_hex": "#0B0E14", "is_light": False},
    "light": {"bg_hex": "#F2F5FA", "is_light": True},
}


def hex_to_linear(hex_str: str):
    s = hex_str.lstrip("#")
    rgb = [int(s[i:i + 2], 16) / 255.0 for i in (0, 2, 4)]
    lin = [c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in rgb]
    return (lin[0], lin[1], lin[2], 1.0)


def smoothstep(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return t * t * (3.0 - 2.0 * t)


def smootherstep(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0)


def clear_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def setup_render(engine="CYCLES", samples=32, fps=30):
    scene = bpy.context.scene
    scene.render.resolution_x = 1920
    scene.render.resolution_y = 720
    scene.render.resolution_percentage = 100
    scene.render.fps = fps
    scene.frame_start = 1
    scene.frame_end = 300
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGBA"
    scene.render.image_settings.color_depth = "8"
    scene.render.film_transparent = True
    scene.render.use_persistent_data = True

    # AgX filmic color management for rich automotive metallic roll-off (no harsh white clipping)
    scene.view_settings.view_transform = "AgX"
    try:
        scene.view_settings.look = "AgX - Medium High Contrast"
    except Exception:
        scene.view_settings.look = "None"
    scene.view_settings.exposure = 0.0
    scene.view_settings.gamma = 1.0

    if engine == "CYCLES":
        scene.render.engine = "CYCLES"
        scene.cycles.samples = samples
        scene.cycles.use_adaptive_sampling = True
        scene.cycles.adaptive_threshold = 0.012
        scene.cycles.use_denoising = True
        scene.cycles.max_bounces = 12
        scene.cycles.diffuse_bounces = 4
        scene.cycles.glossy_bounces = 6
        scene.cycles.transmission_bounces = 8
        scene.cycles.transparent_max_bounces = 8
        scene.cycles.sample_clamp_indirect = 8.0

        prefs = bpy.context.preferences.addons["cycles"].preferences
        for dev_type in ("OPTIX", "CUDA", "HIP", "ONEAPI"):
            try:
                prefs.compute_device_type = dev_type
                devs = prefs.get_devices_for_type(dev_type)
                gpu_devs = [d for d in devs if d.type == dev_type]
                if gpu_devs:
                    for d in devs:
                        d.use = (d.type == dev_type)
                    scene.cycles.device = "GPU"
                    print(f"CYCLES_GPU={dev_type}:{[d.name for d in gpu_devs]}", flush=True)
                    break
            except Exception:
                continue
        if scene.cycles.device == "GPU" and prefs.compute_device_type == "OPTIX":
            scene.cycles.denoiser = "OPTIX"
    else:
        scene.render.engine = "BLENDER_EEVEE_NEXT"
        scene.eevee.taa_render_samples = samples


def import_and_normalize_mg4(glb_path: Path):
    bpy.ops.import_scene.gltf(filepath=str(glb_path))
    root = bpy.data.objects.new("MG4_Root", None)
    bpy.context.collection.objects.link(root)

    top_objs = [o for o in bpy.context.scene.objects if o.parent is None and o != root]
    for o in top_objs:
        o.parent = root

    bpy.context.view_layer.update()

    # Compute world bounds of all meshes
    bmin = Vector((1e9, 1e9, 1e9))
    bmax = Vector((-1e9, -1e9, -1e9))
    for obj in bpy.context.scene.objects:
        if obj.type == "MESH":
            for corner in obj.bound_box:
                wc = obj.matrix_world @ Vector(corner)
                bmin.x = min(bmin.x, wc.x)
                bmin.y = min(bmin.y, wc.y)
                bmin.z = min(bmin.z, wc.z)
                bmax.x = max(bmax.x, wc.x)
                bmax.y = max(bmax.y, wc.y)
                bmax.z = max(bmax.z, wc.z)

    # Normalize to real MG4 length (4.287 m) along Y, centered X/Y, tires resting on Z=0
    raw_len = bmax.y - bmin.y
    scale_factor = 4.287 / raw_len
    root.scale = (scale_factor, scale_factor, scale_factor)
    bpy.context.view_layer.update()

    center_x = 0.5 * (bmin.x + bmax.x) * scale_factor
    center_y = 0.5 * (bmin.y + bmax.y) * scale_factor
    # Sink tires 8mm into Z=0 for realistic grounded rubber weight & zero floating gap
    min_z = bmin.z * scale_factor + 0.008
    root.location = (-center_x, -center_y, -min_z)
    bpy.context.view_layer.update()

    # Re-verify normalized bounds
    nbmin = Vector((1e9, 1e9, 1e9))
    nbmax = Vector((-1e9, -1e9, -1e9))
    for obj in bpy.context.scene.objects:
        if obj.type == "MESH":
            for corner in obj.bound_box:
                wc = obj.matrix_world @ Vector(corner)
                nbmin.x = min(nbmin.x, wc.x)
                nbmin.y = min(nbmin.y, wc.y)
                nbmin.z = min(nbmin.z, wc.z)
                nbmax.x = max(nbmax.x, wc.x)
                nbmax.y = max(nbmax.y, wc.y)
                nbmax.z = max(nbmax.z, wc.z)

    print(f"NORMALIZED_BOUNDS min={tuple(round(v,3) for v in nbmin)} max={tuple(round(v,3) for v in nbmax)}", flush=True)
    return root, nbmin, nbmax


def upgrade_car_materials(is_light: bool):
    """Upgrade every exterior material to physically accurate Cycles ray-traced PBR shaders."""
    # Gloss piano-black roof (Techo -> phong1) & window pillars (Postes -> black)
    for mat_name, rough in (("phong1", 0.03), ("black", 0.08)):
        mat = bpy.data.materials.get(mat_name)
        if mat and mat.use_nodes:
            p = next((n for n in mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            if p:
                p.inputs["Base Color"].default_value = (0.005, 0.006, 0.008, 1.0)
                p.inputs["Metallic"].default_value = 0.05
                p.inputs["Roughness"].default_value = rough
                p.inputs["IOR"].default_value = 1.54
                if "Coat Weight" in p.inputs:
                    p.inputs["Coat Weight"].default_value = 1.0
                    p.inputs["Coat Roughness"].default_value = 0.015

    # Deep matte charcoal-black textured ABS aero cladding, side skirts, splitter & diffuser
    for trim_name, col, met, rough in (
        ("phong2", (0.008, 0.009, 0.011, 1.0), 0.0, 0.55),
        ("blinn9", (0.009, 0.010, 0.012, 1.0), 0.02, 0.52),
        ("blinn6", (0.008, 0.009, 0.011, 1.0), 0.0, 0.56),
    ):
        abs_mat = bpy.data.materials.get(trim_name)
        if abs_mat and abs_mat.use_nodes:
            nt = abs_mat.node_tree
            nt.nodes.clear()
            out = nt.nodes.new("ShaderNodeOutputMaterial")
            p = nt.nodes.new("ShaderNodeBsdfPrincipled")
            nt.links.new(p.outputs["BSDF"], out.inputs["Surface"])
            p.inputs["Base Color"].default_value = col
            p.inputs["Metallic"].default_value = met
            p.inputs["Roughness"].default_value = rough
            p.inputs["Specular IOR Level"].default_value = 0.35
            tc = nt.nodes.new("ShaderNodeTexCoord")
            noise = nt.nodes.new("ShaderNodeTexNoise")
            noise.inputs["Scale"].default_value = 1400.0
            noise.inputs["Detail"].default_value = 4.0
            bump = nt.nodes.new("ShaderNodeBump")
            bump.inputs["Strength"].default_value = 0.04
            bump.inputs["Distance"].default_value = 0.001
            nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
            nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
            nt.links.new(bump.outputs["Normal"], p.inputs["Normal"])

    # Stealth satin-black license plate (removes distracting white configurator plate texture)
    plate_mat = bpy.data.materials.get("pasted__pasted__blinn12")
    if plate_mat and plate_mat.use_nodes:
        nt = plate_mat.node_tree
        nt.nodes.clear()
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        p = nt.nodes.new("ShaderNodeBsdfPrincipled")
        nt.links.new(p.outputs["BSDF"], out.inputs["Surface"])
        p.inputs["Base Color"].default_value = (0.007, 0.008, 0.010, 1.0)
        p.inputs["Metallic"].default_value = 0.05
        p.inputs["Roughness"].default_value = 0.42

    # Architectural Cycles Glass helper: lets direct & shadow rays pass cleanly through glass
    # so glowing LED optics shine vividly and cabin interior shows realistic subtle depth!
    def make_arch_glass(mat_name, tint, trans_weight, rough, shadow_tint):
        g = bpy.data.materials.get(mat_name)
        if not (g and g.use_nodes):
            return
        nt = g.node_tree
        nt.nodes.clear()
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        mix = nt.nodes.new("ShaderNodeMixShader")
        lp = nt.nodes.new("ShaderNodeLightPath")
        p = nt.nodes.new("ShaderNodeBsdfPrincipled")
        tr = nt.nodes.new("ShaderNodeBsdfTransparent")
        tr.inputs["Color"].default_value = shadow_tint

        p.inputs["Base Color"].default_value = tint
        p.inputs["Metallic"].default_value = 0.0
        p.inputs["Roughness"].default_value = rough
        p.inputs["IOR"].default_value = 1.52
        if "Transmission Weight" in p.inputs:
            p.inputs["Transmission Weight"].default_value = trans_weight
        if "Coat Weight" in p.inputs:
            p.inputs["Coat Weight"].default_value = 1.0
            p.inputs["Coat Roughness"].default_value = 0.006

        nt.links.new(lp.outputs["Is Shadow Ray"], mix.inputs["Fac"])
        nt.links.new(p.outputs["BSDF"], mix.inputs[1])
        nt.links.new(tr.outputs["BSDF"], mix.inputs[2])
        nt.links.new(mix.outputs["Shader"], out.inputs["Surface"])

    # Tinted tempered automotive window glass + crystal clear headlight/taillight lenses
    make_arch_glass("windowglass", (0.025, 0.032, 0.042, 1.0), 0.78, 0.010, (0.28, 0.32, 0.36, 1.0))
    make_arch_glass("blinn11", (0.96, 0.98, 1.0, 1.0), 0.97, 0.006, (0.98, 0.99, 1.0, 1.0))
    make_arch_glass("phong5", (0.55, 0.05, 0.06, 1.0), 0.95, 0.008, (0.90, 0.20, 0.20, 1.0))

    # Diamond-cut CNC alloy wheels (pasted__blinn1) & gloss black inserts (pasted__blinn2)
    alloy = bpy.data.materials.get("pasted__blinn1")
    if alloy and alloy.use_nodes:
        p = next((n for n in alloy.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.82, 0.84, 0.87, 1.0)
            p.inputs["Metallic"].default_value = 0.96
            p.inputs["Roughness"].default_value = 0.14

    alloy_blk = bpy.data.materials.get("pasted__blinn2")
    if alloy_blk and alloy_blk.use_nodes:
        p = next((n for n in alloy_blk.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.012, 0.014, 0.017, 1.0)
            p.inputs["Metallic"].default_value = 0.25
            p.inputs["Roughness"].default_value = 0.10
            if "Coat Weight" in p.inputs:
                p.inputs["Coat Weight"].default_value = 1.0

    # Mirror chrome MG emblems & accents
    for cname in ("Chromo_Logo", "chrome", "pasted__pasted__pasted__chrome"):
        cm = bpy.data.materials.get(cname)
        if cm and cm.use_nodes:
            p = next((n for n in cm.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            if p:
                p.inputs["Base Color"].default_value = (0.90, 0.92, 0.95, 1.0)
                p.inputs["Metallic"].default_value = 1.0
                p.inputs["Roughness"].default_value = 0.04

    # Realistic charcoal rubber tires with micro-grain
    tire = bpy.data.materials.get("llantasSG1")
    if tire and tire.use_nodes:
        nt = tire.node_tree
        p = next((n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.016, 0.017, 0.019, 1.0)
            p.inputs["Metallic"].default_value = 0.0
            p.inputs["Roughness"].default_value = 0.62
            tc = nt.nodes.new("ShaderNodeTexCoord")
            noise = nt.nodes.new("ShaderNodeTexNoise")
            noise.inputs["Scale"].default_value = 1400.0
            bump = nt.nodes.new("ShaderNodeBump")
            bump.inputs["Strength"].default_value = 0.04
            bump.inputs["Distance"].default_value = 0.001
            nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
            nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
            nt.links.new(bump.outputs["Normal"], p.inputs["Normal"])

    # Smoked-chrome internal headlight reflector (faros -> phong7) — NO flood emission
    fh = bpy.data.materials.get("phong7")
    if fh and fh.use_nodes:
        p = next((n for n in fh.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.07, 0.08, 0.10, 1.0)
            p.inputs["Metallic"].default_value = 0.96
            p.inputs["Roughness"].default_value = 0.10
            if "Emission Strength" in p.inputs:
                p.inputs["Emission Strength"].default_value = 0.0

    # Razor-sharp illuminated LED DRL blades (faros_prendidos -> Material.001)
    drl = bpy.data.materials.get("Material.001")
    if drl and drl.use_nodes:
        p = next((n for n in drl.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.98, 0.99, 1.0, 1.0)
            if "Emission Color" in p.inputs:
                p.inputs["Emission Color"].default_value = (0.88, 0.95, 1.0, 1.0)
                p.inputs["Emission Strength"].default_value = 14.0 if not is_light else 6.5

    # Smoked ruby taillight housing + vivid glowing crimson LED lightbar
    for th_name in ("lambert4", "phong6"):
        th = bpy.data.materials.get(th_name)
        if th and th.use_nodes:
            p = next((n for n in th.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
            if p:
                p.inputs["Base Color"].default_value = (0.12, 0.005, 0.006, 1.0)
                p.inputs["Metallic"].default_value = 0.65
                p.inputs["Roughness"].default_value = 0.14

    rear_led = bpy.data.materials.get("calaveras prendidas")
    if rear_led and rear_led.use_nodes:
        p = next((n for n in rear_led.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.95, 0.02, 0.02, 1.0)
            if "Emission Color" in p.inputs:
                p.inputs["Emission Color"].default_value = (1.0, 0.04, 0.02, 1.0)
                p.inputs["Emission Strength"].default_value = 12.0 if not is_light else 5.5

    # Clean dark metallic brake calipers
    cal = bpy.data.materials.get("blinn1")
    if cal and cal.use_nodes:
        p = next((n for n in cal.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.14, 0.16, 0.19, 1.0)
            p.inputs["Metallic"].default_value = 0.88
            p.inputs["Roughness"].default_value = 0.24


def apply_paint(paint_key: str):
    """Commercial-grade multi-layer automotive paint with Fresnel metallic flop & liquid clearcoat."""
    cfg = PAINTS[paint_key]
    body = bpy.data.objects["Carroceria"]
    mat = body.data.materials[0]
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()

    out = nt.nodes.new("ShaderNodeOutputMaterial")
    p = nt.nodes.new("ShaderNodeBsdfPrincipled")
    nt.links.new(p.outputs["BSDF"], out.inputs["Surface"])

    base_lin = hex_to_linear(cfg["hex"])
    # Deepen grazing/edge color for realistic metallic tri-coat flop (richer, sculpted body curves!)
    edge_scale = 0.42 if cfg["metallic"] > 0.3 else 0.72
    edge_lin = (base_lin[0] * edge_scale, base_lin[1] * edge_scale, base_lin[2] * edge_scale, 1.0)
    # Subtle warmer/brighter highlight core on facing angles
    core_scale = 1.15 if cfg["metallic"] > 0.3 else 1.02
    core_lin = (min(1.0, base_lin[0] * core_scale), min(1.0, base_lin[1] * core_scale), min(1.0, base_lin[2] * core_scale), 1.0)

    lw = nt.nodes.new("ShaderNodeLayerWeight")
    lw.inputs["Blend"].default_value = 0.38
    mix_col = nt.nodes.new("ShaderNodeMix")
    mix_col.data_type = "RGBA"
    mix_col.inputs[6].default_value = core_lin
    mix_col.inputs[7].default_value = edge_lin
    nt.links.new(lw.outputs["Facing"], mix_col.inputs[0])

    # Subtle Ambient Occlusion multiplied into paint base for razor-sharp panel gaps & handle pockets
    ao = nt.nodes.new("ShaderNodeAmbientOcclusion")
    ao.samples = 4
    ao.inputs["Distance"].default_value = 0.14
    ao_pow = nt.nodes.new("ShaderNodeMath")
    ao_pow.operation = "POWER"
    ao_pow.inputs[1].default_value = 1.6
    nt.links.new(ao.outputs["AO"], ao_pow.inputs[0])

    ao_mul = nt.nodes.new("ShaderNodeMix")
    ao_mul.data_type = "RGBA"
    ao_mul.blend_type = "MULTIPLY"
    ao_mul.inputs[0].default_value = 0.65
    nt.links.new(mix_col.outputs[2], ao_mul.inputs[6])
    nt.links.new(ao_pow.outputs["Value"], ao_mul.inputs[7])
    nt.links.new(ao_mul.outputs[2], p.inputs["Base Color"])

    p.inputs["Metallic"].default_value = cfg["metallic"]
    p.inputs["Roughness"].default_value = max(0.08, cfg["roughness"] - 0.04) if paint_key != "hunter_green_gwh" else cfg["roughness"]
    p.inputs["IOR"].default_value = cfg["ior"]

    if "Coat Weight" in p.inputs:
        p.inputs["Coat Weight"].default_value = cfg["coat"]
        p.inputs["Coat Roughness"].default_value = 0.012 if paint_key != "hunter_green_gwh" else cfg["coat_rough"]
        p.inputs["Coat IOR"].default_value = 1.58 if paint_key != "hunter_green_gwh" else 1.46

    # Ultra-subtle liquid clearcoat polish (no sandy Voronoi noise!)
    if paint_key == "hunter_green_gwh":
        # Velvety satin micro-sheen
        p.inputs["Specular IOR Level"].default_value = 0.42
    elif cfg["flake"] > 0.0:
        # Microscopic metallic flake variation in base roughness only (keeps clearcoat glass-smooth!)
        tc = nt.nodes.new("ShaderNodeTexCoord")
        vor = nt.nodes.new("ShaderNodeTexVoronoi")
        vor.inputs["Scale"].default_value = 7500.0
        mr = nt.nodes.new("ShaderNodeMapRange")
        mr.inputs["To Min"].default_value = max(0.08, cfg["roughness"] - 0.06)
        mr.inputs["To Max"].default_value = cfg["roughness"] + 0.02
        nt.links.new(tc.outputs["Object"], vor.inputs["Vector"])
        nt.links.new(vor.outputs["Distance"], mr.inputs["Value"])
        nt.links.new(mr.outputs["Result"], p.inputs["Roughness"])


def build_studio_environment(theme_key: str, repo_root: Path):
    theme = THEMES[theme_key]
    is_light = theme["is_light"]
    bg_agx = (0.78, 0.84, 0.94, 1.0) if is_light else (0.0022, 0.0036, 0.0068, 1.0)

    # Real 360-degree CC0 Poly Haven Studio HDRI environment for photorealistic ray-traced
    # reflections across metallic paint, clearcoat, chrome, alloy wheels, and Fresnel glass!
    hdr_path = repo_root / "tools" / "mg4-cinema" / "assets" / ("studio_light.hdr" if is_light else "studio_dark.hdr")
    world = bpy.data.worlds.new("StudioWorld")
    bpy.context.scene.world = world
    world.use_nodes = True
    wt = world.node_tree
    wt.nodes.clear()

    w_out = wt.nodes.new("ShaderNodeOutputWorld")
    lp = wt.nodes.new("ShaderNodeLightPath")
    mix = wt.nodes.new("ShaderNodeMixShader")

    bg_cam = wt.nodes.new("ShaderNodeBackground")
    bg_cam.inputs["Color"].default_value = bg_agx
    bg_cam.inputs["Strength"].default_value = 1.0

    tc = wt.nodes.new("ShaderNodeTexCoord")
    mapping = wt.nodes.new("ShaderNodeMapping")
    mapping.inputs["Rotation"].default_value = (0.0, 0.0, math.radians(155.0 if is_light else 135.0))
    env = wt.nodes.new("ShaderNodeTexEnvironment")
    env.image = bpy.data.images.load(str(hdr_path), check_existing=True)

    # Never apply Gamma > 1 to HDRIs (values > 1.0 explode exponentially!); use linear Strength instead
    bg_refl = wt.nodes.new("ShaderNodeBackground")
    bg_refl.inputs["Strength"].default_value = 0.95 if is_light else 0.30

    wt.links.new(tc.outputs["Generated"], mapping.inputs["Vector"])
    wt.links.new(mapping.outputs["Vector"], env.inputs["Vector"])
    wt.links.new(env.outputs["Color"], bg_refl.inputs["Color"])

    wt.links.new(lp.outputs["Is Camera Ray"], mix.inputs["Fac"])
    wt.links.new(bg_refl.outputs["Background"], mix.inputs[1])
    wt.links.new(bg_cam.outputs["Background"], mix.inputs[2])
    wt.links.new(mix.outputs["Shader"], w_out.inputs["Surface"])

    # Studio floor (with film_transparent=True, alpha melts cleanly into exact #0B0E14 / #F2F5FA):
    bpy.ops.mesh.primitive_plane_add(size=40.0, location=(0.0, 0.0, 0.0))
    floor = bpy.context.active_object
    floor.name = "StudioFloor"
    if is_light:
        floor.is_shadow_catcher = True
        floor_mat = bpy.data.materials.new("StudioFloorLightMat")
        floor.data.materials.append(floor_mat)
        floor_mat.use_nodes = True
        p = next((n for n in floor_mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if p:
            p.inputs["Base Color"].default_value = (0.90, 0.92, 0.96, 1.0)
            p.inputs["Roughness"].default_value = 0.90
    else:
        floor_mat = bpy.data.materials.new("StudioFloorMat")
        floor.data.materials.append(floor_mat)
        floor_mat.use_nodes = True
        ft = floor_mat.node_tree
        ft.nodes.clear()

        f_out = ft.nodes.new("ShaderNodeOutputMaterial")
        f_mix = ft.nodes.new("ShaderNodeMixShader")
        f_bsdf = ft.nodes.new("ShaderNodeBsdfPrincipled")
        f_trans = ft.nodes.new("ShaderNodeBsdfTransparent")

        f_bsdf.inputs["Base Color"].default_value = (0.001, 0.0014, 0.0024, 1.0)
        f_bsdf.inputs["Roughness"].default_value = 0.14
        f_bsdf.inputs["Specular IOR Level"].default_value = 0.35
        if "Coat Weight" in f_bsdf.inputs:
            f_bsdf.inputs["Coat Weight"].default_value = 0.5
            f_bsdf.inputs["Coat Roughness"].default_value = 0.08

        ftc = ft.nodes.new("ShaderNodeTexCoord")
        comb = ft.nodes.new("ShaderNodeVectorMath")
        comb.operation = "LENGTH"
        mul = ft.nodes.new("ShaderNodeVectorMath")
        mul.operation = "MULTIPLY"
        mul.inputs[1].default_value = (1.0 / 1.9, 1.0 / 2.6, 0.0)
        ramp = ft.nodes.new("ShaderNodeValToRGB")
        ramp.color_ramp.interpolation = "B_SPLINE"
        ramp.color_ramp.elements[0].position = 0.10
        ramp.color_ramp.elements[0].color = (0.0, 0.0, 0.0, 1.0)
        e_mid = ramp.color_ramp.elements.new(0.45)
        e_mid.color = (0.65, 0.65, 0.65, 1.0)
        ramp.color_ramp.elements[2].position = 0.85
        ramp.color_ramp.elements[2].color = (1.0, 1.0, 1.0, 1.0)

        ft.links.new(ftc.outputs["Object"], mul.inputs[0])
        ft.links.new(mul.outputs["Vector"], comb.inputs[0])
        ft.links.new(comb.outputs["Value"], ramp.inputs["Fac"])
        ft.links.new(ramp.outputs["Color"], f_mix.inputs["Fac"])
        ft.links.new(f_bsdf.outputs["BSDF"], f_mix.inputs[1])
        ft.links.new(f_trans.outputs["BSDF"], f_mix.inputs[2])
        ft.links.new(f_mix.outputs["Shader"], f_out.inputs["Surface"])

    # Soft-gradient automotive scrim area lights (feathered radial emission = zero hard white box edges!)
    def add_soft_scrim(name, loc, target_pt, energy, sx, sy, color=(1.0, 1.0, 1.0), spread_deg=110.0):
        ld = bpy.data.lights.new(name, type="AREA")
        ld.shape = "RECTANGLE"
        ld.size = sx
        ld.size_y = sy
        ld.energy = energy
        ld.color = color
        ld.spread = math.radians(spread_deg)
        ld.use_nodes = True

        lt = ld.node_tree
        lt.nodes.clear()
        l_out = lt.nodes.new("ShaderNodeOutputLight")
        l_em = lt.nodes.new("ShaderNodeEmission")
        l_em.inputs["Color"].default_value = (color[0], color[1], color[2], 1.0)

        # Smooth spherical/elliptical gradient falloff across the softbox face (0 at edges, 1 at center)
        l_geo = lt.nodes.new("ShaderNodeNewGeometry")
        l_map = lt.nodes.new("ShaderNodeMapping")
        l_map.inputs["Location"].default_value = (-0.5, -0.5, 0.0)
        l_map.inputs["Scale"].default_value = (2.0, 2.0, 1.0)
        l_grad = lt.nodes.new("ShaderNodeTexGradient")
        l_grad.gradient_type = "QUADRATIC_SPHERE"
        l_ramp = lt.nodes.new("ShaderNodeValToRGB")
        l_ramp.color_ramp.interpolation = "B_SPLINE"
        l_ramp.color_ramp.elements[0].position = 0.0
        l_ramp.color_ramp.elements[0].color = (0.0, 0.0, 0.0, 1.0)
        l_ramp.color_ramp.elements[1].position = 0.85
        l_ramp.color_ramp.elements[1].color = (1.0, 1.0, 1.0, 1.0)

        lt.links.new(l_geo.outputs["Parametric"], l_map.inputs["Vector"])
        lt.links.new(l_map.outputs["Vector"], l_grad.inputs["Vector"])
        lt.links.new(l_grad.outputs["Fac"], l_ramp.inputs["Fac"])
        lt.links.new(l_ramp.outputs["Color"], l_em.inputs["Strength"])
        lt.links.new(l_em.outputs["Emission"], l_out.inputs["Surface"])

        lo = bpy.data.objects.new(name, ld)
        bpy.context.collection.objects.link(lo)
        lo.location = Vector(loc)
        direction = (Vector(target_pt) - Vector(loc)).normalized()
        lo.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
        lo.visible_camera = False
        return lo

    # Subtle sculptural accent scrims complementing the contrast-graded 360-deg studio HDRI
    # Kept off the floor specular axis so the dark obsidian floor mirrors the car cleanly!
    if is_light:
        add_soft_scrim("KeyFrontLeft", (-5.2, -5.6, 3.8), (0.0, -0.4, 0.75), 240.0, 4.5, 2.0, (1.0, 0.99, 0.97), 85.0)
        add_soft_scrim("RimFrontRight", (5.2, -5.0, 3.4), (0.0, -0.3, 0.75), 160.0, 4.2, 1.8, (0.95, 0.98, 1.0), 85.0)
        add_soft_scrim("SideCreaseLeft", (-6.2, 0.2, 3.0), (0.0, 0.0, 0.85), 200.0, 6.2, 1.4, (0.97, 0.99, 1.0), 75.0)
    else:
        # Dark obsidian studio: sleek narrow glossy rim strips so paint curves glow while black trim stays jet-black!
        for l_obj in (
            add_soft_scrim("KeyFrontLeft", (-4.8, -5.2, 3.4), (0.0, -0.4, 0.78), 110.0, 3.6, 1.0, (1.0, 0.96, 0.92), 60.0),
            add_soft_scrim("RimFrontRight", (4.8, -4.6, 3.1), (0.0, -0.3, 0.78), 80.0, 3.2, 0.9, (0.84, 0.92, 1.0), 60.0),
            add_soft_scrim("SideCreaseLeft", (-5.8, 0.1, 2.8), (0.0, 0.0, 0.85), 95.0, 5.4, 0.75, (0.90, 0.95, 1.0), 55.0),
            add_soft_scrim("RearSculpt", (0.0, 5.2, 3.4), (0.0, 0.5, 0.85), 110.0, 4.2, 0.9, (0.92, 0.96, 1.0), 65.0),
        ):
            l_obj.visible_diffuse = False


def setup_camera_and_rig():
    """Create the tracked 3D camera with exact 5-Hold choreography."""
    cam_data = bpy.data.cameras.new("CinemaCam")
    cam_data.clip_start = 0.02
    cam_data.clip_end = 100.0
    cam_data.sensor_width = 36.0
    cam = bpy.data.objects.new("CinemaCam", cam_data)
    bpy.context.collection.objects.link(cam)
    bpy.context.scene.camera = cam

    target = bpy.data.objects.new("CamTarget", None)
    bpy.context.collection.objects.link(target)

    # Track-To constraint for exterior; we'll switch to direct keyframed transforms for crisp top-down
    # Actually evaluating exact position, target, focal_length, and roll per frame gives 100% deterministic control
    # with zero gimbal lock!
    def lerp(a, b, t):
        return a + (b - a) * t

    def vlerp(a: Vector, b: Vector, t: float) -> Vector:
        return a.lerp(b, t)

    # Key camera poses (car length 4.287m along Y: nose at Y=-2.14, tail at Y=+2.14, height Z=[0, 1.50])
    # Pose 0 (frame 1): Wide ultra-wide 8:3 establishing sweep (full frame utilized, front-left low wide)
    p_intro_cam = Vector((-5.2, -5.8, 0.95))
    p_intro_tgt = Vector((0.85, -0.30, 0.62))
    p_intro_lens = 24.0

    # Pose 1 (frames 37-63): HOLD 1 - Bonnet / Front dead-center (55mm telephoto stance!)
    p_front_cam = Vector((0.0, -8.45, 0.94))
    p_front_tgt = Vector((0.0, -0.45, 0.76))
    p_front_lens = 55.0

    # Pose 2 (frames 94-120): HOLD 2 - Side Profile (68mm telephoto compression, zero distortion!)
    p_side_cam = Vector((-11.80, 0.0, 0.84))
    p_side_tgt = Vector((0.0, 0.0, 0.76))
    p_side_lens = 68.0

    # Pose 2b (frame 146): Pushing straight through the front-left side window into cabin
    p_win_cam = Vector((-0.68, -0.25, 1.12))
    p_win_tgt = Vector((0.35, -0.65, 0.96))
    p_win_lens = 28.0

    # Pose 5a (frame 232): Emerging straight up above the glass roof
    p_roof_cam = Vector((0.0, -0.15, 2.35))
    p_roof_tgt = Vector((0.0, -0.05, 0.65))
    p_roof_lens = 26.0

    # Pose 5 (frames 271-300): HOLD 5 - Bird's-Eye View (90-deg top-down, full car horizontal in 1920x720!)
    p_bird_cam = Vector((0.0, 0.0, 8.20))
    p_bird_tgt = Vector((0.0, 0.0, 0.45))
    p_bird_lens = 36.0

    for f in range(1, 301):
        if f <= 37:
            t = smootherstep((f - 1) / 36.0)
            angle = lerp(math.radians(-42.0), 0.0, t)
            rad = lerp(8.4, 8.45, t)
            z = lerp(0.95, 0.94, t)
            cam_pos = Vector((math.sin(angle) * rad, -math.cos(angle) * rad, z))
            tgt_pos = vlerp(p_intro_tgt, p_front_tgt, t)
            lens = lerp(p_intro_lens, p_front_lens, t)
            up_vec = Vector((0.0, 0.0, 1.0))
        elif f <= 63:
            # HOLD 1: Bonnet / Front
            cam_pos, tgt_pos, lens = p_front_cam, p_front_tgt, p_front_lens
            up_vec = Vector((0.0, 0.0, 1.0))
        elif f <= 94:
            # Orbit smoothly from Front (angle 0) to Side (angle -90 deg)
            t = smootherstep((f - 63) / 31.0)
            angle = lerp(0.0, math.radians(-90.0), t)
            rad = lerp(8.45, 11.80, math.sin(t * math.pi * 0.5))
            cam_pos = Vector((math.sin(angle) * rad, -math.cos(angle) * rad, lerp(0.94, 0.84, t)))
            tgt_pos = vlerp(p_front_tgt, p_side_tgt, t)
            lens = lerp(p_front_lens, p_side_lens, t)
            up_vec = Vector((0.0, 0.0, 1.0))
        elif f <= 120:
            # HOLD 2: Side Profile
            cam_pos, tgt_pos, lens = p_side_cam, p_side_tgt, p_side_lens
            up_vec = Vector((0.0, 0.0, 1.0))
        elif f <= 150:
            # Window Push-Through: accelerate smoothly into side window
            t = smootherstep((f - 120) / 30.0)
            cam_pos = vlerp(p_side_cam, p_win_cam, t)
            tgt_pos = vlerp(p_side_tgt, p_win_tgt, t)
            lens = lerp(p_side_lens, p_win_lens, t)
            up_vec = Vector((0.0, 0.0, 1.0))
        elif f <= 231:
            # Interior holds (Cabin + Steering Wheel) composited cleanly over 3D frame
            cam_pos, tgt_pos, lens = p_roof_cam, p_roof_tgt, p_roof_lens
            up_vec = Vector((-1.0, 0.0, 0.0))
        elif f <= 271:
            # Crane pull-out straight up to 90-deg Bird's-Eye View (nose pointing LEFT)
            t = smootherstep((f - 231) / 40.0)
            cam_pos = vlerp(p_roof_cam, p_bird_cam, t)
            tgt_pos = vlerp(p_roof_tgt, p_bird_tgt, t)
            lens = lerp(p_roof_lens, p_bird_lens, t)
            # Keep car horizontal on screen: nose (-Y) points LEFT (-X_screen),
            # so camera screen-UP (+Y_screen) points along world +X (or -X).
            # At cam=(0,0,+Z) looking (0,0,0): forward=(0,0,-1).
            # If up=(1,0,0), right = forward x up = (0,0,-1) x (1,0,0) = (0,-1,0) -> nose (-Y) is RIGHT!
            # So up=(-1,0,0) -> right = (0,0,-1) x (-1,0,0) = (0,+1,0) -> tail (+Y) is RIGHT, nose (-Y) is LEFT!
            up_vec = Vector((-1.0, 0.0, 0.0))
        else:
            # HOLD 5: Bird's-Eye View
            cam_pos, tgt_pos, lens = p_bird_cam, p_bird_tgt, p_bird_lens
            up_vec = Vector((-1.0, 0.0, 0.0))

        # Compute exact orientation matrix from forward & up_vec
        forward = (tgt_pos - cam_pos).normalized()
        right = forward.cross(up_vec).normalized()
        true_up = right.cross(forward).normalized()
        # Blender camera looks down -Z, +X right, +Y up
        rot_mat = Euler().to_matrix()
        rot_mat[0][0], rot_mat[1][0], rot_mat[2][0] = right.x, right.y, right.z
        rot_mat[0][1], rot_mat[1][1], rot_mat[2][1] = true_up.x, true_up.y, true_up.z
        rot_mat[0][2], rot_mat[1][2], rot_mat[2][2] = -forward.x, -forward.y, -forward.z

        cam.location = cam_pos
        cam.rotation_mode = "QUATERNION"
        cam.rotation_quaternion = rot_mat.to_quaternion()
        cam_data.lens = lens

        cam.keyframe_insert(data_path="location", frame=f)
        cam.keyframe_insert(data_path="rotation_quaternion", frame=f)
        cam_data.keyframe_insert(data_path="lens", frame=f)


def build_interior_compositor(theme_key: str, repo_root: Path):
    """Compose the high-res RHD Cabin and centered Steering Wheel holds seamlessly
    into frames 138-246 using Blender's Compositor so interior motion and crossfades
    are ultra-crisp and 100% consistent across all 10 paint finishes."""
    scene = bpy.context.scene
    scene.use_nodes = True
    nt = scene.node_tree
    nt.nodes.clear()

    is_light = THEMES[theme_key]["is_light"]
    res_dir = repo_root / "app" / "src" / "main" / "res" / "drawable-nodpi"
    v3_dir = repo_root / "app" / "src" / "main" / "assets" / "v3" / "volcano_orange_nfz"
    cabin_path = v3_dir / ("cabin_top_light.webp" if is_light else "cabin_top_dark.webp")
    if not cabin_path.exists():
        cabin_path = repo_root / "tools" / "mg4-cinema" / "frames_v3" / f"cabin_top_{theme_key}.png"
    wheel_path = res_dir / ("mg4_wheel_light.webp" if is_light else "mg4_wheel_dark.webp")

    rl = nt.nodes.new("CompositorNodeRLayers")
    comp = nt.nodes.new("CompositorNodeComposite")

    # Load RHD Cabin & create a true RGBA feathered Wheel PNG so Scale(FIT) blends
    # imperceptibly into #0B0E14 / #F2F5FA (Blender ignores in-memory alpha edits on JPGs).
    cabin_img = bpy.data.images.load(str(cabin_path), check_existing=True)
    wheel_src = bpy.data.images.load(str(wheel_path), check_existing=False)
    w, h = wheel_src.size
    px = list(wheel_src.pixels[:])
    fade_x = max(1, int(w * 0.24))
    fade_y = max(1, int(h * 0.14))
    for y in range(h):
        ay = 1.0
        if y < fade_y:
            ay = smootherstep(y / float(fade_y))
        elif y >= h - fade_y:
            ay = smootherstep((h - 1 - y) / float(fade_y))
        row = y * w
        for x in range(w):
            ax = 1.0
            if x < fade_x:
                ax = smootherstep(x / float(fade_x))
            elif x >= w - fade_x:
                ax = smootherstep((w - 1 - x) / float(fade_x))
            px[(row + x) * 4 + 3] = ax * ay

    wheel_rgba_path = repo_root / "tools" / "mg4-cinema" / "assets" / f"wheel_{theme_key}_rgba.png"
    wheel_rgba_path.parent.mkdir(parents=True, exist_ok=True)
    wheel_img = bpy.data.images.new(f"wheel_{theme_key}_rgba", width=w, height=h, alpha=True)
    wheel_img.pixels.foreach_set(px)
    wheel_img.filepath_raw = str(wheel_rgba_path)
    wheel_img.file_format = "PNG"
    wheel_img.save()
    wheel_img = bpy.data.images.load(str(wheel_rgba_path), check_existing=False)

    n_cabin = nt.nodes.new("CompositorNodeImage")
    n_cabin.image = cabin_img
    n_wheel = nt.nodes.new("CompositorNodeImage")
    n_wheel.image = wheel_img

    # Scale source plates to 1920x720 and back with exact theme RGB so zero black bars ever appear
    bg_rgb = nt.nodes.new("CompositorNodeRGB")
    bg_rgb.outputs[0].default_value = hex_to_linear(THEMES[theme_key]["bg_hex"])

    def fit_1920x720(img_node, frame_method, name_prefix):
        sc = nt.nodes.new("CompositorNodeScale")
        sc.space = "RENDER_SIZE"
        sc.frame_method = frame_method
        tr = nt.nodes.new("CompositorNodeTransform")
        tr.name = name_prefix
        tr.filter_type = "BICUBIC"
        ao = nt.nodes.new("CompositorNodeAlphaOver")
        nt.links.new(img_node.outputs["Image"], sc.inputs["Image"])
        nt.links.new(sc.outputs["Image"], tr.inputs["Image"])
        nt.links.new(bg_rgb.outputs[0], ao.inputs[1])
        nt.links.new(tr.outputs["Image"], ao.inputs[2])
        return tr, ao

    tr_cabin, out_cabin = fit_1920x720(n_cabin, "CROP", "CabinTransform")
    tr_wheel, out_wheel = fit_1920x720(n_wheel, "FIT", "WheelTransform")

    for f in range(1, 301):
        # Cabin scale/offset
        if f <= 151:
            t = smootherstep((f - 135) / 16.0)
            c_scale = 0.94 + 0.06 * t
            c_x = 0.0
            c_y = 0.0
        elif f <= 180:
            c_scale, c_x, c_y = 1.0, 0.0, 0.0
        elif f <= 205:
            t = smootherstep((f - 180) / 25.0)
            c_scale = 1.0 + 0.85 * t
            c_x = -410.0 * t
            c_y = -25.0 * t
        else:
            c_scale, c_x, c_y = 1.85, -410.0, -25.0

        tr_cabin.inputs["Scale"].default_value = c_scale
        tr_cabin.inputs["X"].default_value = c_x
        tr_cabin.inputs["Y"].default_value = c_y
        tr_cabin.inputs["Scale"].keyframe_insert(data_path="default_value", frame=f)
        tr_cabin.inputs["X"].keyframe_insert(data_path="default_value", frame=f)
        tr_cabin.inputs["Y"].keyframe_insert(data_path="default_value", frame=f)

        # Wheel scale/offset (FIT fills 720px height cleanly with exact bg_rgb on sides)
        if f <= 205:
            t = smootherstep((f - 185) / 20.0)
            w_scale = 0.84 + 0.14 * t
            w_y = -18.0 * (1.0 - t)
        elif f <= 231:
            w_scale, w_y = 0.98, 0.0
        else:
            t = smootherstep((f - 231) / 16.0)
            w_scale = 0.98 - 0.18 * t
            w_y = -80.0 * t

        tr_wheel.inputs["Scale"].default_value = w_scale
        tr_wheel.inputs["X"].default_value = 0.0
        tr_wheel.inputs["Y"].default_value = w_y
        tr_wheel.inputs["Scale"].keyframe_insert(data_path="default_value", frame=f)
        tr_wheel.inputs["Y"].keyframe_insert(data_path="default_value", frame=f)

    # Mix Cabin -> Wheel
    mix_cw = nt.nodes.new("CompositorNodeMixRGB")
    mix_cw.blend_type = "MIX"
    nt.links.new(out_cabin.outputs["Image"], mix_cw.inputs[1])
    nt.links.new(out_wheel.outputs["Image"], mix_cw.inputs[2])

    # Mix 3D RenderLayer -> Interior (Cabin/Wheel) -> 3D Bird's-Eye
    mix_final = nt.nodes.new("CompositorNodeMixRGB")
    mix_final.blend_type = "MIX"
    nt.links.new(rl.outputs["Image"], mix_final.inputs[1])
    nt.links.new(mix_cw.outputs["Image"], mix_final.inputs[2])
    nt.links.new(mix_final.outputs["Image"], comp.inputs["Image"])

    for f in range(1, 301):
        # Cabin -> Wheel crossfade across 188..204
        if f <= 188:
            cw_fac = 0.0
        elif f <= 204:
            cw_fac = smootherstep((f - 188) / 16.0)
        else:
            cw_fac = 1.0
        mix_cw.inputs["Fac"].default_value = cw_fac
        mix_cw.inputs["Fac"].keyframe_insert(data_path="default_value", frame=f)

        # 3D -> Interior (136..150), Interior (150..231), Interior -> 3D (231..247)
        if f <= 136:
            int_fac = 0.0
        elif f <= 150:
            int_fac = smootherstep((f - 136) / 14.0)
        elif f <= 231:
            int_fac = 1.0
        elif f <= 247:
            int_fac = 1.0 - smootherstep((f - 231) / 16.0)
        else:
            int_fac = 0.0
        mix_final.inputs["Fac"].default_value = int_fac
        mix_final.inputs["Fac"].keyframe_insert(data_path="default_value", frame=f)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--theme", required=True, choices=list(THEMES.keys()))
    parser.add_argument("--paint", required=True, choices=list(PAINTS.keys()))
    parser.add_argument("--samples", type=int, default=32)
    parser.add_argument("--engine", default="CYCLES", choices=["CYCLES", "EEVEE"])
    parser.add_argument("--frames", nargs="*", type=int, help="Optional specific frames (e.g. holds) for fast test")
    parser.add_argument("--out-dir", type=Path, required=True)
    args = parser.parse_args(sys.argv[sys.argv.index("--") + 1:])

    repo_root = Path.cwd()
    glb_path = repo_root / "tools" / "mg4-cinema" / "assets" / "mg-mg4" / "source" / "m_mg4.glb"

    clear_scene()
    setup_render(engine=args.engine, samples=args.samples, fps=30)
    import_and_normalize_mg4(glb_path)
    upgrade_car_materials(THEMES[args.theme]["is_light"])
    apply_paint(args.paint)
    build_studio_environment(args.theme, repo_root)
    setup_camera_and_rig()
    # Subtle optical Fog Glow glare on bright LED DRLs & taillights (preserves RGBA alpha cleanly!)
    scene = bpy.context.scene
    scene.use_nodes = True
    nt = scene.node_tree
    nt.nodes.clear()
    rl = nt.nodes.new("CompositorNodeRLayers")
    glare = nt.nodes.new("CompositorNodeGlare")
    glare.glare_type = "FOG_GLOW"
    glare.quality = "HIGH"
    glare.threshold = 2.4
    glare.size = 7
    glare.mix = -0.65
    comp = nt.nodes.new("CompositorNodeComposite")
    nt.links.new(rl.outputs["Image"], glare.inputs["Image"])
    nt.links.new(glare.outputs["Image"], comp.inputs["Image"])

    out_dir = args.out_dir if args.out_dir.is_absolute() else (repo_root / args.out_dir)
    out_dir = out_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    scene = bpy.context.scene

    if args.frames:
        for f in args.frames:
            scene.frame_set(f)
            scene.render.filepath = str(out_dir / f"frame_{f:04d}.png")
            bpy.ops.render.render(write_still=True)
            print(f"RENDERED_FRAME={f}", flush=True)
    else:
        import shutil
        # Static Hold ranges + pure-interior window (151..231 composited in FFmpeg):
        # render first frame of each range once and copy to the rest!
        hold_ranges = [
            (37, 63),    # Hold 1: Bonnet / Front
            (94, 120),   # Hold 2: Side Profile
            (150, 231),  # Pure interior (Cabin RHD + Steering Wheel composited in FFmpeg)
            (271, 300),  # Hold 5: Bird's-Eye View
        ]
        copy_from = {}
        for start, end in hold_ranges:
            for f in range(start + 1, end + 1):
                copy_from[f] = start

        for f in range(1, 301):
            target = out_dir / f"frame_{f:04d}.png"
            if f in copy_from:
                src = out_dir / f"frame_{copy_from[f]:04d}.png"
                shutil.copy2(src, target)
                continue
            scene.frame_set(f)
            scene.render.filepath = str(target)
            bpy.ops.render.render(write_still=True)
        print(f"RENDERED_SEQUENCE={args.paint}_{args.theme}", flush=True)


if __name__ == "__main__":
    main()
