/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package is.xyz.filepicker;

import is.xyz.mpv.R;

import android.content.Context;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.os.Environment;
import android.os.FileObserver;
import android.os.OperationCanceledException;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.loader.content.AsyncTaskLoader;
import androidx.loader.content.Loader;

import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An implementation of the picker which allows you to select a file from the internal/external
 * storage (SD-card) on a device.
 */
public class FilePickerFragment extends AbstractFilePickerFragment<File> {

    protected static final int PERMISSIONS_REQUEST_ID = 1001;
    protected boolean showHiddenItems = false;
    protected FileFilter filterPredicate = null;
    private File mRequestedPath = null;

    public FilePickerFragment() {
    }

    /**
     * This method is used to dictate whether hidden files and folders should be shown or not
     *
     * @param showHiddenItems whether hidden items should be shown or not
     */
    public void showHiddenItems(boolean showHiddenItems){
        this.showHiddenItems = showHiddenItems;
    }

    /**
     * Returns if hidden items are shown or not
     *
     * @return true if hidden items are shown, otherwise false
     */

    public boolean areHiddenItemsShown(){
        return showHiddenItems;
    }

    /**
     * This method is used to set the filter that determines the files to be shown
     *
     * @param predicate filter implementation or null
     */
    public void setFilterPredicate(@Nullable FileFilter predicate) {
        this.filterPredicate = predicate;
        refresh(mCurrentPath);
    }

    /**
     * Returns the filter that determines the files to be shown
     *
     * @return filter implementation or null
     */
    public @Nullable FileFilter getFilterPredicate() {
        return this.filterPredicate;
    }

    /**
     * @return true if all-files access has been granted.
     */
    public static boolean hasPermission(@NonNull Context context, @NonNull File path) {
        return Environment.isExternalStorageManager();
    }

    @Override
    protected boolean hasPermission(@NonNull File path) {
        return hasPermission(requireContext(), path);
    }

    /**
     * Request all-files access through the system settings.
     */
    @Override
    protected void handlePermission(@NonNull File path) {
        mRequestedPath = path;
        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + requireContext().getPackageName()));
        try {
            startActivityForResult(intent, PERMISSIONS_REQUEST_ID);
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "Per-app all-files access settings unavailable", e);
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                        PERMISSIONS_REQUEST_ID);
            } catch (ActivityNotFoundException fallbackError) {
                Log.e(TAG, "All-files access settings unavailable", fallbackError);
                Toast.makeText(requireContext(), R.string.all_files_settings_unavailable,
                        Toast.LENGTH_LONG).show();
                if (mListener != null)
                    mListener.onCancelled();
            }
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        if (requestCode != PERMISSIONS_REQUEST_ID)
            return;
        if (Environment.isExternalStorageManager()) {
            if (mRequestedPath != null)
                refresh(mRequestedPath);
            if (mListener != null)
                mListener.onPermissionGranted();
        } else {
            Toast.makeText(getContext(), R.string.nnf_permission_external_write_denied,
                    Toast.LENGTH_SHORT).show();
            // Treat this as a cancel press
            if (mListener != null)
                mListener.onCancelled();
        }
    }

    /**
     * Return true if the path is a directory and not a file.
     *
     * @param path either a file or directory
     * @return true if path is a directory, false if file
     */
    @Override
    public boolean isDir(@NonNull final File path) {
        return path.isDirectory();
    }

    /**
     * @param path either a file or directory
     * @return filename of path
     */
    @NonNull
    @Override
    public String getName(@NonNull File path) {
        return path.getName();
    }

    /**
     * Return the path to the parent directory. Should return the root if
     * from is root.
     *
     * @param from either a file or directory
     * @return the parent directory
     */
    @NonNull
    @Override
    public File getParent(@NonNull final File from) {
        if (from.getPath().equals(getRoot().getPath())) {
            // Already at root, we can't go higher
            return from;
        } else if (from.getParentFile() != null) {
            return from.getParentFile();
        } else {
            return from;
        }
    }

    /**
     * Convert the path to the type used.
     *
     * @param path either a file or directory
     * @return File representation of the string path
     */
    @NonNull
    @Override
    public File pathFromString(@NonNull final String path) {
        return new File(path);
    }

    /**
     * @param path either a file or directory
     * @return the full path to the file
     */
    @NonNull
    @Override
    public String pathToString(@NonNull final File path) {
        return path.getPath();
    }

    /**
     * Get the root path.
     *
     * @return the highest allowed path, which is "/" by default
     */
    @NonNull
    @Override
    public File getRoot() {
        return new File("/");
    }

    /**
     * Get a loader that lists the Files in the current path,
     * and monitors changes.
     */
    @NonNull
    @Override
    public Loader<List<File>> getLoader() {
        return new AsyncTaskLoader<>(requireContext()) {
            FileObserver fileObserver;

            @Override
            public List<File> loadInBackground() {
                throwIfCancelled();
                File[] listFiles = mCurrentPath.listFiles();
                if (listFiles == null) {
                    Log.e(TAG, "FilePickerFragment: IO error while listing files in " + mCurrentPath.toString());
                    return new ArrayList<>(0);
                }

                ArrayList<File> files = new ArrayList<>(listFiles.length);
                for (File f : listFiles) {
                    throwIfCancelled();
                    if (f.isHidden() && !areHiddenItemsShown())
                        continue;
                    if (filterPredicate != null && !filterPredicate.accept(f))
                        continue;
                    files.add(f);
                }

                Collections.sort(files, (lhs, rhs) -> {
                    throwIfCancelled();
                    return compareFiles(lhs, rhs);
                });

                return files;
            }

            private void throwIfCancelled() {
                if (isLoadInBackgroundCanceled())
                    throw new OperationCanceledException();
            }

            /**
             * Handles a request to start the Loader.
             */
            @Override
            protected void onStartLoading() {
                super.onStartLoading();
                stopWatching();

                // handle if directory does not exist. Fall back to root.
                if (mCurrentPath == null || !mCurrentPath.isDirectory()) {
                    mCurrentPath = getRoot();
                }

                // Start watching for changes
                fileObserver = new FileObserver(mCurrentPath.getPath(),
                        FileObserver.CREATE |
                                FileObserver.DELETE
                                | FileObserver.MOVED_FROM | FileObserver.MOVED_TO
                ) {

                    @Override
                    public void onEvent(int event, String path) {
                        // Reload
                        onContentChanged();
                    }
                };
                fileObserver.startWatching();

                forceLoad();
            }

            /**
             * Stop disk monitoring while the picker is not visible.
             */
            @Override
            protected void onStopLoading() {
                cancelLoad();
                stopWatching();
            }

            private void stopWatching() {
                if (fileObserver != null) {
                    fileObserver.stopWatching();
                    fileObserver = null;
                }
            }

            /**
             * Handles a request to completely reset the Loader.
             */
            @Override
            protected void onReset() {
                super.onReset();
                onStopLoading();
            }
        };
    }

    /**
     * Compare two files to determine their relative sort order. This follows the usual
     * comparison interface. Override to determine your own custom sort order.
     * <p/>
     * Default behaviour is to place directories before files, but sort them alphabetically
     * otherwise.
     *
     * @param lhs File on the "left-hand side"
     * @param rhs File on the "right-hand side"
     * @return -1 if if lhs should be placed before rhs, 0 if they are equal,
     * and 1 if rhs should be placed before lhs
     */
    protected int compareFiles(@NonNull File lhs, @NonNull File rhs) {
        final boolean ldir = lhs.isDirectory(), rdir = rhs.isDirectory();
        if (ldir != rdir)
            return rdir ? 1 : -1;
        return naturalCompare(lhs.getName(), rhs.getName());
    }

    private static final String TAG = "mpv";
}
