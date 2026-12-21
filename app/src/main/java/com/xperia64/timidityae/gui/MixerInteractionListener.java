package com.xperia64.timidityae.gui;

/** Callbacks shared by the channel meter and mini-keyboard mixer surfaces. */
public interface MixerInteractionListener {
    void onMixerStateChanged();
    void onChannelSelected(int channel, int originalProgram);
}
