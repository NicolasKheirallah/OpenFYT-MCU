package org.openfyt.companion;

import android.view.View;
import java.util.ArrayList;
import java.util.EnumMap;

/** Keep the same controls and form values across MCU reconnects. */
final class FeatureViews {
    private final EnumMap<OpenFytProtocol.Option, ArrayList<View>> controls =
            new EnumMap<>(OpenFytProtocol.Option.class);

    View add(OpenFytProtocol.Option option, View view) {
        ArrayList<View> group = controls.get(option);
        if (group == null) {
            group = new ArrayList<>();
            controls.put(option, group);
        }
        group.add(view);
        return view;
    }

    void update(OpenFytProtocol.FeatureInfo info) {
        for (OpenFytProtocol.Option option : controls.keySet()) {
            int visibility = info == null || info.supports(option) ? View.VISIBLE : View.GONE;
            for (View view : controls.get(option)) view.setVisibility(visibility);
        }
    }
}
