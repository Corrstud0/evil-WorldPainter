/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

/*
 * DimensionPropertiesDialog.java
 *
 * Created on 10-jun-2011, 18:38:59
 */
package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;

import java.awt.*;

/**
 *
 * @author pepijn
 */
public class DimensionPropertiesDialog extends WorldPainterDialog {
    /** Creates new form DimensionPropertiesDialog */
    public DimensionPropertiesDialog(Window parent, Dimension dimension, ColourScheme colourScheme, CustomBiomeManager customBiomeManager) {
        this(parent, dimension, colourScheme, customBiomeManager, false);
    }
    
    /** Creates new form DimensionPropertiesDialog */
    public DimensionPropertiesDialog(Window parent, Dimension dimension, ColourScheme colourScheme, CustomBiomeManager customBiomeManager, boolean defaultSettingsMode) {
        super(parent);
        
        initComponents();
        
        if (defaultSettingsMode) {
            worldPropertiesEditor1.init(colourScheme, customBiomeManager, dimension, DimensionPropertiesEditor.Mode.DEFAULT_SETTINGS);
            setTitle("Edit Default Dimension Properties");
        } else {
            worldPropertiesEditor1.init(colourScheme, customBiomeManager, dimension, DimensionPropertiesEditor.Mode.EDITOR);
            setTitle("Edit " + dimension.getName() + " Properties");
        }
        
        rootPane.setDefaultButton(jButton2);

        scaleToUI();
        pack();
        setLocationRelativeTo(parent);
    }
    
    public void ok() {
        if (worldPropertiesEditor1.saveSettings()) {
            super.ok();
        }
    }
    
    @SuppressWarnings("unchecked")
    private void initComponents() {

        jButton1 = new javax.swing.JButton();
        jButton2 = new javax.swing.JButton();
        worldPropertiesEditor1 = new org.pepsoft.worldpainter.DimensionPropertiesEditor();

        setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        setTitle("Edit Dimension Properties");

        jButton1.setText("Cancel");
        jButton1.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                jButton1ActionPerformed(evt);
            }
        });

        jButton2.setText("OK");
        jButton2.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                jButton2ActionPerformed(evt);
            }
        });

        getContentPane().add(worldPropertiesEditor1, BorderLayout.CENTER);
        getContentPane().add(SettingsForm.buttons(jButton2, jButton1), BorderLayout.SOUTH);
    }

    private void jButton2ActionPerformed(java.awt.event.ActionEvent evt) {
        ok();
    }

    private void jButton1ActionPerformed(java.awt.event.ActionEvent evt) {
        cancel();
    }

    private javax.swing.JButton jButton1;
    private javax.swing.JButton jButton2;
    private org.pepsoft.worldpainter.DimensionPropertiesEditor worldPropertiesEditor1;

    private static final long serialVersionUID = 1L;
}