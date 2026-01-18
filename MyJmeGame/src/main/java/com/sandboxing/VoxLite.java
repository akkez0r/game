package com.sandboxing;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.font.BitmapText;
import com.jme3.input.KeyInput;
import com.jme3.input.MouseInput;
import com.jme3.input.controls.*;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial.CullHint;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.debug.WireBox;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.plugins.AWTLoader;
import com.jme3.util.BufferUtils;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.*;

public class VoxLite extends SimpleApplication implements ActionListener, AnalogListener {

    private enum AppMode { MENU, GAME }
    private AppMode mode = AppMode.MENU;

    // ----- Alt+F4 quit -----
    private boolean altDown = false;

    // ----- World settings -----
    private static final int CX = 16, CY = 64, CZ = 16;
    private static final int VIEW_RADIUS = 4, UNLOAD_PAD = 1;
    private static final byte AIR=0, DIRT=1, GRASS=2, STONE=3;

    // Single-tile atlas => no seams
    private final float uvPad = 0f;

    private static class Chunk {
        final int cx, cz;
        final byte[][][] b = new byte[CX][CY][CZ];
        Geometry geom; boolean dirty = true;
        Chunk(int cx,int cz){ this.cx=cx; this.cz=cz; }
    }
    private final Map<Long,Chunk> chunks = new HashMap<>();
    private static long key(int cx,int cz){ return (((long)cx)<<32) ^ (cz & 0xffffffffL); }
    private long seed = 1337;
    private int centerCX = Integer.MIN_VALUE, centerCZ = Integer.MIN_VALUE;

    private Material blockMat;
    private Geometry blockHitbox;
    private Geometry playerHitbox;

    private BitmapText crosshair, fpsText, lockHint;

    // Player AABB controller
    private Vector3f playerPos = new Vector3f(0.5f, 30f, 0.5f);
    private Vector3f vel = new Vector3f();
    private boolean onGround=false, fwd, back, left, right, jump;
    private float walkSpeed=6f, gravity=20f, jumpSpeed=7.5f;
    private float radius=0.35f, height=1.80f, eyeHeight=1.62f;
    private static final float EPS=0.0001f;

    private boolean mouseLocked = false;
    private float yaw=0f, pitch=0f, mouseSensitivity=2.0f;

    private float fpsAccum=0f; private int fpsFrames=0;

    // ----- Menu UI -----
    private Node menuUi;
    private RectButton btnSingle, btnMulti;

    private static class RectButton {
        float x,y,w,h; Node node; BitmapText label;
        RectButton(float x,float y,float w,float h,Node node,BitmapText label){
            this.x=x;this.y=y;this.w=w;this.h=h;this.node=node;this.label=label;
        }
        boolean hit(Vector2f p){ return p.x>=x && p.x<=x+w && p.y>=y && p.y<=y+h; }
    }

    public static void main(String[] args) {
        VoxLite app = new VoxLite();
        app.setShowSettings(false);
        AppSettings s = new AppSettings(true);
        s.setResolution(1920,1080);
        s.setVSync(true);
        app.setSettings(s);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        assetManager.registerLocator("", ClasspathLocator.class);

        // IMPORTANT: disable jME default ESC-to-exit mapping
        // (SimpleApplication sets INPUT_MAPPING_EXIT by default)
        if (inputManager.hasMapping(INPUT_MAPPING_EXIT)) {
            inputManager.deleteMapping(INPUT_MAPPING_EXIT);
        }

        // ----- Inputs -----
        inputManager.addMapping("Forward", new KeyTrigger(KeyInput.KEY_W));
        inputManager.addMapping("Back",    new KeyTrigger(KeyInput.KEY_S));
        inputManager.addMapping("Left",    new KeyTrigger(KeyInput.KEY_D)); // D = left
        inputManager.addMapping("Right",   new KeyTrigger(KeyInput.KEY_A)); // A = right
        inputManager.addMapping("Jump",    new KeyTrigger(KeyInput.KEY_SPACE));

        inputManager.addMapping("Break",   new MouseButtonTrigger(MouseInput.BUTTON_LEFT));
        inputManager.addMapping("Place",   new MouseButtonTrigger(MouseInput.BUTTON_RIGHT));
        inputManager.addMapping("Regen",   new KeyTrigger(KeyInput.KEY_R));

        // Mouse look
        inputManager.addMapping("LookLeft",  new MouseAxisTrigger(MouseInput.AXIS_X,true));
        inputManager.addMapping("LookRight", new MouseAxisTrigger(MouseInput.AXIS_X,false));
        inputManager.addMapping("LookUp",    new MouseAxisTrigger(MouseInput.AXIS_Y,true));
        inputManager.addMapping("LookDown",  new MouseAxisTrigger(MouseInput.AXIS_Y,false));

        // Mouse lock/unlock
        inputManager.addMapping("UnlockMouse", new KeyTrigger(KeyInput.KEY_ESCAPE));
        inputManager.addMapping("Click",      new MouseButtonTrigger(MouseInput.BUTTON_LEFT));

        // Alt+F4 quit (KeyTrigger has no modifiers, so we track altDown + f4)
        inputManager.addMapping("AltL", new KeyTrigger(KeyInput.KEY_LMENU));
        inputManager.addMapping("AltR", new KeyTrigger(KeyInput.KEY_RMENU));
        inputManager.addMapping("F4",   new KeyTrigger(KeyInput.KEY_F4));

        inputManager.addListener(this,
                "Forward","Back","Left","Right","Jump",
                "Break","Place","Regen","UnlockMouse","Click",
                "AltL","AltR","F4"
        );
        inputManager.addListener(this,"LookLeft","LookRight","LookUp","LookDown");

        // ----- HUD -----
        crosshair = new BitmapText(guiFont,false);
        crosshair.setText("+");
        crosshair.setCullHint(CullHint.Always);
        guiNode.attachChild(crosshair);

        fpsText = new BitmapText(guiFont,false);
        fpsText.setLocalTranslation(10, settings.getHeight()-10, 0);
        fpsText.setText("FPS: --");
        fpsText.setCullHint(CullHint.Always);
        guiNode.attachChild(fpsText);

        lockHint = new BitmapText(guiFont,false);
        lockHint.setLocalTranslation(10, settings.getHeight()-30, 0);
        lockHint.setCullHint(CullHint.Always);
        guiNode.attachChild(lockHint);

        // ----- Materials -----
        blockMat = new Material(assetManager,"Common/MatDefs/Misc/Unshaded.j3md");
        Texture atlas = makeGreenAtlas();
        atlas.setMagFilter(Texture.MagFilter.Nearest);
        atlas.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        atlas.setWrap(Texture.WrapMode.Repeat);
        blockMat.setTexture("ColorMap", atlas);

        // Menu
        buildMenuUi();
        setMouseLocked(false);
        flyCam.setEnabled(false);

        // Camera
        cam.setLocation(playerPos.add(0, eyeHeight, 0));
        applyCameraRotation();
        viewPort.setBackgroundColor(new ColorRGBA(0.55f,0.75f,0.9f,1f));
    }

    // ----- Menu -----
    private void buildMenuUi() {
        if (menuUi != null) guiNode.detachChild(menuUi);
        menuUi = new Node("menu");
        float sw = settings.getWidth(), sh = settings.getHeight();

        BitmapText title = new BitmapText(guiFont, false);
        title.setText("VoxLite");
        title.setLocalScale(2f);
        title.setLocalTranslation(sw/2f - title.getLineWidth(), sh*0.75f, 0);
        menuUi.attachChild(title);

        btnSingle = makeButton("Singleplayer", sw/2f - 200, sh*0.52f, 400, 60, new ColorRGBA(0.2f,0.6f,0.2f,1f));
        btnMulti  = makeButton("Multiplayer (coming soon)", sw/2f - 200, sh*0.40f, 400, 60, new ColorRGBA(0.35f,0.35f,0.35f,1f));
        menuUi.attachChild(btnSingle.node);
        menuUi.attachChild(btnMulti.node);

        guiNode.attachChild(menuUi);
    }

    private RectButton makeButton(String text, float x, float y, float w, float h, ColorRGBA col) {
        Geometry bg = new Geometry("btn", new Quad(w, h));
        Material m = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        m.setColor("Color", col);
        bg.setMaterial(m);
        bg.setLocalTranslation(x, y, 0);

        BitmapText label = new BitmapText(guiFont, false);
        label.setText(text);
        float lx = x + (w - label.getLineWidth())/2f;
        float ly = y + (h - label.getLineHeight())/2f + label.getLineHeight();
        label.setLocalTranslation(lx, ly, 1);

        Node n = new Node("btnNode");
        n.attachChild(bg); n.attachChild(label);
        return new RectButton(x,y,w,h,n,label);
    }

    private void startSingleplayer() {
        menuUi.setCullHint(CullHint.Always);
        crosshair.setCullHint(CullHint.Inherit);
        fpsText.setCullHint(CullHint.Inherit);
        lockHint.setCullHint(CullHint.Inherit);

        // Hitboxes
        if (blockHitbox == null) {
            WireBox wb = new WireBox(0.501f,0.501f,0.501f);
            blockHitbox = new Geometry("blockHitbox", wb);
            Material om = new Material(assetManager,"Common/MatDefs/Misc/Unshaded.j3md");
            om.setColor("Color", ColorRGBA.Yellow);
            om.getAdditionalRenderState().setLineWidth(2f);
            om.getAdditionalRenderState().setDepthTest(false);
            blockHitbox.setMaterial(om);
            blockHitbox.setCullHint(CullHint.Always);
            rootNode.attachChild(blockHitbox);
        }
        if (playerHitbox == null) {
            WireBox pwb = new WireBox(radius+0.01f, height*0.5f+0.01f, radius+0.01f);
            playerHitbox = new Geometry("playerHitbox", pwb);
            Material pm = new Material(assetManager,"Common/MatDefs/Misc/Unshaded.j3md");
            pm.setColor("Color", new ColorRGBA(0.2f,1f,1f,1f));
            pm.getAdditionalRenderState().setLineWidth(2f);
            pm.getAdditionalRenderState().setDepthTest(false);
            playerHitbox.setMaterial(pm);
            rootNode.attachChild(playerHitbox);
        }

        updateStreamingCenter(Math.floorDiv((int)Math.floor(playerPos.x), CX),
                Math.floorDiv((int)Math.floor(playerPos.z), CZ), true);

        setMouseLocked(true);
        mode = AppMode.GAME;
    }

    // ----- Update -----
    @Override
    public void simpleUpdate(float tpf) {
        if (mode == AppMode.GAME && mouseLocked && inputManager.isCursorVisible())
            inputManager.setCursorVisible(false);

        crosshair.setLocalTranslation(settings.getWidth()/2f, settings.getHeight()/2f, 0);

        if (mode == AppMode.MENU) return;

        // Streaming center
        int pcx = Math.floorDiv((int)Math.floor(playerPos.x), CX);
        int pcz = Math.floorDiv((int)Math.floor(playerPos.z), CZ);
        if (pcx != centerCX || pcz != centerCZ) updateStreamingCenter(pcx, pcz, false);

        // Movement
        if (mouseLocked) {
            Vector3f f = new Vector3f((float)Math.sin(yaw), 0, (float)Math.cos(yaw)).normalizeLocal();
            Vector3f r = new Vector3f(f.z, 0, -f.x);
            Vector3f wish = new Vector3f();
            if (fwd)  wish.addLocal(f);
            if (back) wish.subtractLocal(f);
            if (right) wish.addLocal(r);
            if (left)  wish.subtractLocal(r);
            if (wish.lengthSquared() > 0) wish.normalizeLocal().multLocal(walkSpeed);
            vel.x = wish.x; vel.z = wish.z;
            vel.y -= gravity * tpf;
            if (jump && onGround) { vel.y = jumpSpeed; onGround = false; }
        } else {
            vel.x = vel.z = 0;
        }

        playerPos = moveWithCollisions(playerPos, vel, tpf);
        cam.setLocation(new Vector3f(playerPos.x, playerPos.y + eyeHeight, playerPos.z));

        if (playerHitbox != null)
            playerHitbox.setLocalTranslation(playerPos.x, playerPos.y + height*0.5f, playerPos.z);

        rebuildDirtyChunks(2);
        updateBlockHitbox();
        lockHint.setText(mouseLocked ? "" : "Click to lock mouse (ESC to unlock)");

        fpsAccum += tpf; fpsFrames++;
        if (fpsAccum >= 0.5f) {
            fpsText.setText("FPS: " + Math.round(fpsFrames / fpsAccum));
            fpsAccum = 0f; fpsFrames = 0;
        }
    }

    // ----- Look -----
    @Override
    public void onAnalog(String name, float value, float tpf) {
        if (mode != AppMode.GAME || !mouseLocked) return;
        float d = value * mouseSensitivity;
        if ("LookLeft".equals(name))  yaw += d;
        if ("LookRight".equals(name)) yaw -= d;
        if ("LookUp".equals(name))    pitch += d;
        if ("LookDown".equals(name))  pitch -= d;
        if (yaw > Math.PI) yaw -= (float)(2*Math.PI);
        if (yaw < -Math.PI) yaw += (float)(2*Math.PI);
        float maxP = (float)Math.toRadians(89);
        pitch = Math.max(-maxP, Math.min(maxP, pitch));
        applyCameraRotation();
    }
    private void applyCameraRotation(){ cam.setRotation(new Quaternion().fromAngles(pitch, yaw, 0f)); }

    // ----- Actions -----
    @Override
    public void onAction(String name, boolean isPressed, float tpf) {

        // Track ALT for Alt+F4 quit
        if ("AltL".equals(name) || "AltR".equals(name)) {
            altDown = isPressed;
            return;
        }
        if ("F4".equals(name) && isPressed) {
            if (altDown) {
                stop(); // Alt+F4 quits
            }
            return;
        }

        // ESC now only unlocks mouse (no quitting)
        if ("UnlockMouse".equals(name) && isPressed) {
            if (mode == AppMode.GAME) setMouseLocked(false);
            return;
        }

        // Left click handles menu click and re-lock
        if ("Click".equals(name) && isPressed) {
            if (mode == AppMode.MENU) {
                Vector2f p = inputManager.getCursorPosition();
                if (btnSingle.hit(p)) { startSingleplayer(); return; }
                if (btnMulti.hit(p))  { btnMulti.label.setText("Multiplayer (coming soon)"); return; }
            } else if (mode == AppMode.GAME && !mouseLocked) {
                setMouseLocked(true);
                return; // consume click so it doesn't break a block
            }
        }

        if (mode != AppMode.GAME) return;

        switch (name) {
            case "Forward": fwd = isPressed; return;
            case "Back":    back = isPressed; return;
            case "Left":    left = isPressed; return;
            case "Right":   right = isPressed; return;
            case "Jump":    jump = isPressed; return;

            case "Regen":
                if (isPressed) { seed = System.currentTimeMillis(); updateStreamingCenter(centerCX, centerCZ, true); }
                return;

            case "Break":
                if (isPressed && mouseLocked) {
                    RaycastHit h = raycast(cam.getLocation(), cam.getDirection(), 6f);
                    if (h != null) setBlock(h.wx, h.wy, h.wz, AIR);
                }
                return;

            case "Place":
                if (isPressed && mouseLocked) {
                    RaycastHit h = raycast(cam.getLocation(), cam.getDirection(), 6f);
                    if (h != null) {
                        int px = h.wx + h.nx, py = h.wy + h.ny, pz = h.wz + h.nz;
                        if (!blockWouldOverlapPlayer(px, py, pz)) setBlock(px, py, pz, GRASS);
                    }
                }
                return;
        }
    }

    private void setMouseLocked(boolean lock){
        mouseLocked = lock;
        inputManager.setCursorVisible(!lock);
    }

    // ----- World streaming -----
    private void updateStreamingCenter(int ccx, int ccz, boolean forceRegen) {
        centerCX = ccx; centerCZ = ccz;

        Set<Long> target = new HashSet<>();
        for (int z=ccz-VIEW_RADIUS; z<=ccz+VIEW_RADIUS; z++)
            for (int x=ccx-VIEW_RADIUS; x<=ccx+VIEW_RADIUS; x++)
                target.add(key(x,z));

        List<Long> rm = new ArrayList<>();
        for (Map.Entry<Long,Chunk> e : chunks.entrySet()) {
            Chunk c = e.getValue();
            if (Math.abs(c.cx-ccx) > VIEW_RADIUS+UNLOAD_PAD || Math.abs(c.cz-ccz) > VIEW_RADIUS+UNLOAD_PAD) {
                if (c.geom != null) rootNode.detachChild(c.geom);
                rm.add(e.getKey());
            }
        }
        for (Long k : rm) chunks.remove(k);

        for (Long k : target) {
            int x = (int)(k>>32), z = (int)(k.intValue());
            Chunk c = chunks.get(k);
            if (c == null || forceRegen) {
                if (c != null && c.geom != null) rootNode.detachChild(c.geom);
                chunks.put(k, generateChunk(x,z));
            }
        }
        rebuildDirtyChunks(Integer.MAX_VALUE);
    }

    private void rebuildDirtyChunks(int budget){
        int built=0;
        for (Chunk c : chunks.values()) if (c.dirty){
            buildChunkMesh(c); c.dirty=false;
            if (++built >= budget) break;
        }
    }

    private Chunk generateChunk(int ccx, int ccz){
        Chunk c = new Chunk(ccx, ccz);
        for (int x=0; x<CX; x++)
            for (int z=0; z<CZ; z++) {
                int wx = ccx*CX + x, wz = ccz*CZ + z;
                int h = baseTerrainHeight(wx, wz);
                for (int y=0; y<CY; y++) {
                    if (y > h)         c.b[x][y][z] = AIR;
                    else if (y == h)   c.b[x][y][z] = GRASS;
                    else if (y >= h-3) c.b[x][y][z] = DIRT;
                    else               c.b[x][y][z] = STONE;
                }
            }
        c.dirty = true;
        return c;
    }

    private void buildChunkMesh(Chunk c){
        MeshBuilder mb = new MeshBuilder(uvPad);
        int ox=c.cx*CX, oz=c.cz*CZ;
        for (int x=0;x<CX;x++) for (int y=0;y<CY;y++) for (int z=0;z<CZ;z++){
            byte id=c.b[x][y][z]; if (id==AIR) continue;
            int wx=ox+x, wz=oz+z;
            if (!solid(wx+1,y,wz)) mb.addFace(x,y,z,0,0);
            if (!solid(wx-1,y,wz)) mb.addFace(x,y,z,1,0);
            if (!solid(wx,y+1,wz)) mb.addFace(x,y,z,2,0);
            if (!solid(wx,y-1,wz)) mb.addFace(x,y,z,3,0);
            if (!solid(wx,y,wz+1)) mb.addFace(x,y,z,4,0);
            if (!solid(wx,y,wz-1)) mb.addFace(x,y,z,5,0);
        }
        Mesh mesh=mb.toMesh();
        if (c.geom!=null) rootNode.detachChild(c.geom);
        c.geom=new Geometry("chunk_"+c.cx+"_"+c.cz, mesh);
        c.geom.setMaterial(blockMat);
        c.geom.setLocalTranslation(ox,0,oz);
        rootNode.attachChild(c.geom);
    }

    private byte getBlock(int wx,int wy,int wz){
        if (wy<0 || wy>=CY) return AIR;
        int ccx=Math.floorDiv(wx,CX), ccz=Math.floorDiv(wz,CZ);
        int lx=Math.floorMod(wx,CX), lz=Math.floorMod(wz,CZ);
        Chunk c=chunks.get(key(ccx,ccz));
        if (c==null) return AIR;
        return c.b[lx][wy][lz];
    }
    private void setBlock(int wx,int wy,int wz,byte id){
        if (wy<0 || wy>=CY) return;
        int ccx=Math.floorDiv(wx,CX), ccz=Math.floorDiv(wz,CZ);
        int lx=Math.floorMod(wx,CX), lz=Math.floorMod(wz,CZ);
        Chunk c=chunks.get(key(ccx,ccz));
        if (c==null) c=generateChunk(ccx,ccz);
        c.b[lx][wy][lz]=id;
        rebuildChunkNow(ccx,ccz);
        if (lx==0)     rebuildChunkNow(ccx-1,ccz);
        if (lx==CX-1)  rebuildChunkNow(ccx+1,ccz);
        if (lz==0)     rebuildChunkNow(ccx,ccz-1);
        if (lz==CZ-1)  rebuildChunkNow(ccx,ccz+1);
    }
    private void rebuildChunkNow(int ccx,int ccz){
        Chunk n=chunks.get(key(ccx,ccz));
        if (n!=null){ buildChunkMesh(n); n.dirty=false; }
    }
    private boolean solid(int wx,int wy,int wz){
        if (wy<0) return true;
        if (wy>=CY) return false;
        return getBlock(wx,wy,wz)!=AIR;
    }

    // ----- Physics -----
    private Vector3f moveWithCollisions(Vector3f p, Vector3f v, float dt){
        float newX = moveAxisX(p, v.x*dt, p.y, p.z);
        float newZ = moveAxisZ(newX, p, v.z*dt);
        MoveYResult yRes = moveAxisY(newX, newZ, p.y, v.y*dt);
        if (yRes.hitGround && v.y<0){ onGround=true; vel.y=0; } else onGround=false;
        return new Vector3f(newX,yRes.newY,newZ);
    }
    private float moveAxisX(Vector3f p,float dx,float y,float z){
        float targetX=p.x+dx;
        float minY=y, maxY=y+height, minZ=z-radius, maxZ=z+radius;
        int y0=(int)Math.floor(minY), y1=(int)Math.floor(maxY-EPS);
        int z0=(int)Math.floor(minZ), z1=(int)Math.floor(maxZ-EPS);
        if (dx>0){ float maxX=targetX+radius; int bx=(int)Math.floor(maxX);
            for(int by=y0;by<=y1;by++) for(int bz=z0;bz<=z1;bz++) if (solid(bx,by,bz)) targetX=Math.min(targetX, bx-radius-EPS);
        } else if (dx<0){ float minX=targetX-radius; int bx=(int)Math.floor(minX);
            for(int by=y0;by<=y1;by++) for(int bz=z0;bz<=z1;bz++) if (solid(bx,by,bz)) targetX=Math.max(targetX, bx+1+radius+EPS);
        }
        return targetX;
    }
    private float moveAxisZ(float newX, Vector3f p, float dz){
        float targetZ=p.z+dz;
        float minY=p.y, maxY=p.y+height, minX=newX-radius, maxX=newX+radius;
        int y0=(int)Math.floor(minY), y1=(int)Math.floor(maxY-EPS);
        int x0=(int)Math.floor(minX), x1=(int)Math.floor(maxX-EPS);
        if (dz>0){ float maxZ=targetZ+radius; int bz=(int)Math.floor(maxZ);
            for(int by=y0;by<=y1;by++) for(int bx=x0;bx<=x1;bx++) if (solid(bx,by,bz)) targetZ=Math.min(targetZ, bz-radius-EPS);
        } else if (dz<0){ float minZ=targetZ-radius; int bz=(int)Math.floor(minZ);
            for(int by=y0;by<=y1;by++) for(int bx=x0;bx<=x1;bx++) if (solid(bx,by,bz)) targetZ=Math.max(targetZ, bz+1+radius+EPS);
        }
        return targetZ;
    }
    private static class MoveYResult { float newY; boolean hitGround; }
    private MoveYResult moveAxisY(float x,float z,float y,float dy){
        MoveYResult r=new MoveYResult();
        float targetY=y+dy;
        float minX=x-radius, maxX=x+radius, minZ=z-radius, maxZ=z+radius;
        int x0=(int)Math.floor(minX), x1=(int)Math.floor(maxX-EPS);
        int z0=(int)Math.floor(minZ), z1=(int)Math.floor(maxZ-EPS);
        if (dy>0){ float maxY=targetY+height; int by=(int)Math.floor(maxY);
            for(int bx=x0;bx<=x1;bx++) for(int bz=z0;bz<=z1;bz++) if (solid(bx,by,bz)) targetY=Math.min(targetY, by-height-EPS);
            r.newY=targetY; r.hitGround=false;
        } else if (dy<0){ float minY=targetY; int by=(int)Math.floor(minY); boolean hit=false;
            for(int bx=x0;bx<=x1;bx++) for(int bz=z0;bz<=z1;bz++) if (solid(bx,by,bz)) { targetY=Math.max(targetY, by+1+EPS); hit=true; }
            r.newY=targetY; r.hitGround=hit;
        } else { r.newY=y; r.hitGround=false; }
        return r;
    }

    // ----- Mesh builder -----
    private static class MeshBuilder {
        private final List<Float> pos=new ArrayList<>(), uv=new ArrayList<>();
        private final List<Integer> idx=new ArrayList<>();
        private final float pad;
        MeshBuilder(float pad){ this.pad=pad; }

        void addFace(int x,int y,int z,int face,int tile){
            int base=pos.size()/3;
            switch(face){
                case 0: addV(x+1,y  ,z  ); addV(x+1,y+1,z  ); addV(x+1,y+1,z+1); addV(x+1,y  ,z+1); break;
                case 1: addV(x  ,y  ,z+1); addV(x  ,y+1,z+1); addV(x  ,y+1,z  ); addV(x  ,y  ,z  ); break;
                case 2: addV(x  ,y+1,z  ); addV(x  ,y+1,z+1); addV(x+1,y+1,z+1); addV(x+1,y+1,z  ); break;
                case 3: addV(x  ,y  ,z+1); addV(x  ,y  ,z  ); addV(x+1,y  ,z  ); addV(x+1,y  ,z+1); break;
                case 4: addV(x  ,y  ,z+1); addV(x+1,y  ,z+1); addV(x+1,y+1,z+1); addV(x  ,y+1,z+1); break;
                case 5: addV(x+1,y  ,z  ); addV(x  ,y  ,z  ); addV(x  ,y+1,z  ); addV(x+1,y+1,z  ); break;
            }
            float u0=0f+pad, v0=0f+pad, u1=1f-pad, v1=1f-pad;
            uv.add(u0); uv.add(v0); uv.add(u0); uv.add(v1); uv.add(u1); uv.add(v1); uv.add(u1); uv.add(v0);
            idx.add(base); idx.add(base+1); idx.add(base+2);
            idx.add(base); idx.add(base+2); idx.add(base+3);
        }

        private void addV(float x,float y,float z){ pos.add(x); pos.add(y); pos.add(z); }

        Mesh toMesh(){
            Mesh m=new Mesh();
            FloatBuffer pb=BufferUtils.createFloatBuffer(toF(pos));
            FloatBuffer tb=BufferUtils.createFloatBuffer(toF(uv));
            IntBuffer ib=BufferUtils.createIntBuffer(toI(idx));
            m.setBuffer(Type.Position,3,pb);
            m.setBuffer(Type.TexCoord,2,tb);
            m.setBuffer(Type.Index,3,ib);
            m.setMode(Mesh.Mode.Triangles);
            m.updateCounts(); m.updateBound();
            return m;
        }

        private float[] toF(List<Float> l){ float[] a=new float[l.size()]; for(int i=0;i<l.size();i++) a[i]=l.get(i); return a; }
        private int[] toI(List<Integer> l){ int[] a=new int[l.size()]; for(int i=0;i<l.size();i++) a[i]=l.get(i); return a; }
    }

    // ----- Raycast + hitbox -----
    private RaycastHit raycast(Vector3f o, Vector3f d, float max){
        double x=o.x,y=o.y,z=o.z;
        int wx=(int)Math.floor(x), wy=(int)Math.floor(y), wz=(int)Math.floor(z);
        double dx=d.x,dy=d.y,dz=d.z;
        int sx=dx>0?1:dx<0?-1:0, sy=dy>0?1:dy<0?-1:0, sz=dz>0?1:dz<0?-1:0;

        double tMaxX=sx!=0?((sx>0?(wx+1-x):(x-wx))/Math.abs(dx)):Double.POSITIVE_INFINITY;
        double tMaxY=sy!=0?((sy>0?(wy+1-y):(y-wy))/Math.abs(dy)):Double.POSITIVE_INFINITY;
        double tMaxZ=sz!=0?((sz>0?(wz+1-z):(z-wz))/Math.abs(dz)):Double.POSITIVE_INFINITY;

        double tDeltaX=sx!=0?(1.0/Math.abs(dx)):Double.POSITIVE_INFINITY;
        double tDeltaY=sy!=0?(1.0/Math.abs(dy)):Double.POSITIVE_INFINITY;
        double tDeltaZ=sz!=0?(1.0/Math.abs(dz)):Double.POSITIVE_INFINITY;

        int nx=0,ny=0,nz=0; double t=0;
        while(t<=max){
            if (getBlock(wx,wy,wz)!=AIR){
                RaycastHit h=new RaycastHit();
                h.wx=wx; h.wy=wy; h.wz=wz; h.nx=nx; h.ny=ny; h.nz=nz;
                return h;
            }
            if (tMaxX<tMaxY && tMaxX<tMaxZ){ wx+=sx; t=tMaxX; tMaxX+=tDeltaX; nx=-sx; ny=0; nz=0; }
            else if (tMaxY<tMaxZ){ wy+=sy; t=tMaxY; tMaxY+=tDeltaY; nx=0; ny=-sy; nz=0; }
            else { wz+=sz; t=tMaxZ; tMaxZ+=tDeltaZ; nx=0; ny=0; nz=-sz; }
        }
        return null;
    }
    private static class RaycastHit { int wx,wy,wz,nx,ny,nz; }

    private void updateBlockHitbox(){
        if (blockHitbox == null) return;
        RaycastHit h=raycast(cam.getLocation(), cam.getDirection(), 6f);
        if (h==null) blockHitbox.setCullHint(CullHint.Always);
        else {
            blockHitbox.setLocalTranslation(h.wx+0.5f, h.wy+0.5f, h.wz+0.5f);
            blockHitbox.setCullHint(CullHint.Inherit);
        }
    }

    // ----- Terrain noise -----
    private int baseTerrainHeight(int wx,int wz){
        float h = 10f*oct(wx,wz,64, seed) + 6f*oct(wx,wz,32, seed+101) + 3f*oct(wx,wz,16, seed+202);
        int base=14;
        int height=Math.round(base+h);
        if (height<1) height=1;
        if (height>CY-2) height=CY-2;
        return height;
    }
    private float oct(int x,int z,int s,long k){ float fx=x/(float)s, fz=z/(float)s; return bilerp(fx,fz,k)-0.5f; }
    private float bilerp(float x,float z,long s){
        int x0=(int)Math.floor(x), z0=(int)Math.floor(z), x1=x0+1, z1=z0+1;
        float sx=x-x0, sz=z-z0;
        float v00=hash2f(x0,z0,s), v10=hash2f(x1,z0,s), v01=hash2f(x0,z1,s), v11=hash2f(x1,z1,s);
        float vx0=lerp(v00,v10,smooth(sx)), vx1=lerp(v01,v11,smooth(sx));
        return lerp(vx0,vx1,smooth(sz));
    }
    private float hash2f(int x,int z,long s){
        long n=(x*0x27d4eb2dL)^(z*0x165667b1L)^(s*0x9e3779b97f4a7c15L);
        n^=(n>>>15); n*=0x85ebca6bL; n^=(n>>>13); n*=0xc2b2ae35L; n^=(n>>>16);
        return ((n & 0xffffffffL)/(float)0x100000000L);
    }
    private float lerp(float a,float b,float t){ return a+(b-a)*t; }
    private float smooth(float t){ return t*t*(3f-2f*t); }

    private boolean blockWouldOverlapPlayer(int bx,int by,int bz){
        float minX=playerPos.x-radius, maxX=playerPos.x+radius;
        float minY=playerPos.y, maxY=playerPos.y+height;
        float minZ=playerPos.z-radius, maxZ=playerPos.z+radius;
        return !(bx+1<=minX || bx>=maxX || by+1<=minY || by>=maxY || bz+1<=minZ || bz>=maxZ);
    }

    // ----- Green atlas -----
    private Texture makeGreenAtlas(){
        int s=64;
        BufferedImage img=new BufferedImage(s,s,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g=img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
        g.setColor(new Color(60,190,60)); g.fillRect(0,0,s,s);
        g.setColor(new Color(45,150,45)); g.fillRect(0,s-6,s,6);
        g.dispose();
        AWTLoader loader=new AWTLoader();
        return new Texture2D(loader.load(img,false));
    }
}   