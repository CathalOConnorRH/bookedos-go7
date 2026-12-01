// SPDX-License-Identifier: AGPL-3.0-only
package android.app.search;
// compile-only stub of the framework's @SystemApi class (Android 17 QPR2 signatures); not dexed
public final class SearchTarget {
    public int getResultType() { return 0; } public String getLayoutType() { return null; } public String getId() { return null; }
    public String getParentId() { return null; } public float getScore() { return 0; } public boolean isHidden() { return false; }
    public String getPackageName() { return null; } public android.os.UserHandle getUserHandle() { return null; }
    public SearchAction getSearchAction() { return null; } public android.os.Bundle getExtras() { return null; }
    public static final class Builder {
        public Builder(int type, String layout, String id) {}
        public Builder setScore(float f) { return this; } public Builder setShouldHide(boolean b) { return this; }
        public Builder setSearchAction(SearchAction a) { return this; } public Builder setParentId(String s) { return this; }
        public Builder setPackageName(String s) { return this; } public Builder setUserHandle(android.os.UserHandle u) { return this; }
        public Builder setExtras(android.os.Bundle b) { return this; } public SearchTarget build() { return null; }
    }
}
