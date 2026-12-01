// SPDX-License-Identifier: AGPL-3.0-only
package android.app.search;
// compile-only stub of the framework's @SystemApi class (Android 17 QPR2 signatures); not dexed
public final class SearchAction {
    public String getId() { return null; } public CharSequence getTitle() { return null; }
    public CharSequence getSubtitle() { return null; } public CharSequence getContentDescription() { return null; }
    public android.content.Intent getIntent() { return null; } public android.os.UserHandle getUserHandle() { return null; }
    public android.os.Bundle getExtras() { return null; } public android.graphics.drawable.Icon getIcon() { return null; }
    public static final class Builder {
        public Builder(String id, String title) {}
        public Builder setIcon(android.graphics.drawable.Icon i) { return this; } public Builder setIntent(android.content.Intent i) { return this; }
        public Builder setSubtitle(CharSequence s) { return this; } public Builder setContentDescription(CharSequence s) { return this; }
        public Builder setUserHandle(android.os.UserHandle u) { return this; } public Builder setExtras(android.os.Bundle b) { return this; }
        public SearchAction build() { return null; }
    }
}
