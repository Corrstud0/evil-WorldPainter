package org.pepsoft.worldpainter.axiom;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.fonts.inter.FlatInterFont;

import javax.swing.*;

/**
 * A dark look and feel which imitates the editor of the Axiom Minecraft mod. The colours and metrics are in
 * {@code AxiomLaf.properties}.
 */
public class AxiomLaf extends FlatDarkLaf {
    @Override
    public String getName() {
        return "Axiom";
    }

    @Override
    public String getDescription() {
        return "Look and feel resembling the Axiom Minecraft mod";
    }

    /**
     * Install the look and feel. FlatLaf does its own scaling, so the look and feel should not be scaled again.
     */
    public static void install(float uiScale) throws UnsupportedLookAndFeelException {
        System.setProperty("flatlaf.uiScale", Float.toString(uiScale));
        FlatInterFont.install();
        FlatLaf.setPreferredFontFamily(FlatInterFont.FAMILY);
        UIManager.setLookAndFeel(new AxiomLaf());
    }

    public static boolean isActive() {
        return UIManager.getLookAndFeel() instanceof AxiomLaf;
    }
}
