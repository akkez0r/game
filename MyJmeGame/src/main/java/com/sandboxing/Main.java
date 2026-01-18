package com.sandboxing;

import com.jme3.app.SimpleApplication;
import com.jme3.math.ColorRGBA;

public class Main extends SimpleApplication {
    public static void main(String[] args) { new Main().start(); }
    @Override public void simpleInitApp() {
        viewPort.setBackgroundColor(ColorRGBA.Cyan);
        flyCam.setMoveSpeed(10f);
    }
}