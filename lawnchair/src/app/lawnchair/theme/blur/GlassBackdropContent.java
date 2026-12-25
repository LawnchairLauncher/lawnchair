/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.theme.blur;

import android.graphics.Canvas;

import androidx.annotation.NonNull;

/**
 * A view that hosts glass and also draws content of its own outside its child views, such as
 * the folder icon's preview items. Glass surfaces above it can't replay its display list, because
 * that list holds its blur region, so they ask for this content instead.
 */
public interface GlassBackdropContent {

    /**
     * Draws the view's own content, in its local coordinates, without any glass. Child views are
     * drawn separately.
     */
    void drawGlassBackdropContent(@NonNull Canvas canvas);
}
