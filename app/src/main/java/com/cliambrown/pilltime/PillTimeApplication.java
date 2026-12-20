package com.cliambrown.pilltime;

import static android.app.PendingIntent.FLAG_IMMUTABLE;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.SQLException;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.app.NotificationManagerCompat;
import androidx.preference.PreferenceManager;

import com.cliambrown.pilltime.doses.Dose;
import com.cliambrown.pilltime.doses.InvalidDoseException;
import com.cliambrown.pilltime.meds.InvalidMedException;
import com.cliambrown.pilltime.meds.Med;
import com.cliambrown.pilltime.notifications.AlarmBroadcastReceiver;
import com.cliambrown.pilltime.notifications.NotificationsHelper;
import com.cliambrown.pilltime.utilities.DbHelper;
import com.cliambrown.pilltime.utilities.ThemeHelper;
import com.cliambrown.pilltime.utilities.Utils;

import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

public class PillTimeApplication extends Application {

    private Context context;
    DbHelper dbHelper;
    private final List<Med> meds = new ArrayList<>();
    public static final String CHANNEL_ID = "NOTIFICATION_SERVICE_CHANNEL";
    SharedPreferences prefs;
    public String medSort;

    public void onCreate() {
        super.onCreate();
        context = getApplicationContext();
        dbHelper = new DbHelper(context);
        prefs = PreferenceManager.getDefaultSharedPreferences(context);
        medSort = prefs.getString("med_sort", getString(R.string.med_sort_value_latest));
        loadMeds();
        AppCompatDelegate.setDefaultNightMode(ThemeHelper.getThemeFromPrefs(context));
        createNotificationChannel();
    }

    public DbHelper getDbHelper() { return dbHelper; }

    public void showToast(int stringID) {
        showToast(getString(stringID));
    }
    public void showToast(String msg) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
    }

    public void logException(Throwable e) {
        if (e.getMessage() != null) Log.e(context.getPackageName(), e.getMessage());
        if (e.getCause() != null && e.getCause().getMessage() != null) {
            Log.e(context.getPackageName(), e.getCause().getMessage());
        }
        Log.e(context.getPackageName(), Arrays.toString(e.getStackTrace()));
    }

    public void handleDbError(String introMessage, String message) {
        showToast(introMessage + " " + message);
    }

    public void handleDbError(int introMessageID, int messageID) {
        showToast(getString(introMessageID) + " " + getString(messageID));
    }

    public void handleDbError(int introMessageID, int messageID, Throwable e) {
        showToast(getString(introMessageID) + " " + getString(messageID));
        logException(e);
    }

    public void handleDbError(String introMessage, String message, Throwable e) {
        showToast(introMessage + " " + message);
        logException(e);
    }

    public void handleDbError(String introMessage, Throwable e) {
        Throwable cause = e.getCause();
        String message;
        if (cause != null) message = cause.getLocalizedMessage();
        else message = e.getLocalizedMessage();
        handleDbError(introMessage, message);
        logException(e);
    }

    public void handleMedSaveError(String message) {
        handleDbError(getString(R.string.error_saving_med), message);
    }

    public void handleMedSaveError(Throwable e) {
        handleDbError(getString(R.string.error_saving_med), e);
    }

    public void handleDoseSaveError(String message) {
        handleDbError(getString(R.string.error_saving_dose), message);
    }

    public void handleDoseSaveError(Throwable e) {
        handleDbError(getString(R.string.error_saving_dose), e);
    }

    public void loadMeds() {
        meds.clear();
        meds.addAll(dbHelper.getAllMeds());
        for (Med med : meds) {
            List<Dose> doses = dbHelper.getDoses(med);
            med.setHasLoadedAllDoses(doses.size() < 21);
            int doseCount = 0;
            for (Dose dose : doses) {
                med.addDoseToEnd(dose);
                ++doseCount;
                if (doseCount >= 20) break;
            }
            med.updateTimes(dbHelper);
        }
    }

    public void clearDb() {
        dbHelper.clearDB();
        meds.clear();
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.DB_CLEARED");
        sendBroadcast(intent);
        showToast(R.string.database_cleared);
        NotificationsHelper.rescheduleAllNotifications(context);
    }

    public void repairDb() {
        dbHelper.repairDb();
        loadMeds();
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.DB_REPAIRED");
        sendBroadcast(intent);
        showToast(R.string.database_repaired);
        NotificationsHelper.rescheduleAllNotifications(context);
    }

    public List<Med> getMeds() {
        return meds;
    }

    public Med getMed(int medID) {
        for (Med med : meds) {
            if (med.getId() == medID) return med;
        }
        return null;
    }

    public boolean saveNewMed(Med med) {
        int insertID;
        try {
            insertID = dbHelper.insertMed(med);
        } catch (InvalidMedException | SQLException e) {
            handleMedSaveError(e);
            return false;
        }
        if (insertID < 0) {
            handleMedSaveError(getString(R.string.error_saving_to_database));
            return false;
        }
        med.setId(insertID);
        med.updateTimes(dbHelper);
        Med listMed;
        int position = -1;
        for (int i=0; i<meds.size(); ++i) {
            listMed = meds.get(i);
            if (med.sortBefore(listMed, medSort, context)) {
                position = i;
                break;
            }
        }
        if (position > -1) {
            meds.add(position, med);
        } else {
            meds.add(med);
        }
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.MED_ADDED");
        intent.putExtra("medID", med.getId());
        sendBroadcast(intent);
        showToast(R.string.med_saved);
        return true;
    }

    public boolean setMed(Med med) {
        boolean updated;
        try {
            updated = dbHelper.updateMed(med);
        } catch (InvalidMedException | SQLException e) {
            handleMedSaveError(e);
            return false;
        }
        if (!updated) {
            handleMedSaveError(getString(R.string.error_saving_to_database));
            return false;
        }
        int medID = med.getId();
        for (Med listMed : meds) {
            if (listMed.getId() == medID) {
                boolean rescheduleNotifications = med.getDoseHours() != listMed.getDoseHours();

                listMed.setName(med.getName());
                listMed.setMaxDose(med.getMaxDose());
                listMed.setDoseHours(med.getDoseHours());
                listMed.setColor(med.getColor());
                listMed.setIsInventoryTracked(med.getIsInventoryTracked());
                listMed.setReportedInventory(med.getReportedInventory());
                listMed.setInventoryReportedAt(med.getInventoryReportedAt());
                listMed.setDefaultDoseCount(med.getDefaultDoseCount());
                listMed.setShowDayDoseCount(med.getShowDayDoseCount());
                listMed.setOverrideGlobalNotifyDefaults(med.getOverrideGlobalNotifyDefaults());
                listMed.setNotifyDefault(med.getNotifyDefault());
                listMed.setNotifySoundDefault(med.getNotifySoundDefault());
                listMed.updateTimes(dbHelper);
                Intent intent = new Intent();
                intent.setAction("com.cliambrown.broadcast.MED_EDITED");
                intent.putExtra("medID", med.getId());
                sendBroadcast(intent);

                if (medSort.equals(getString(R.string.med_sort_value_alpha))) repositionMed(listMed);
                showToast(R.string.med_saved);
                if (rescheduleNotifications) {
                    NotificationsHelper.rescheduleAllNotifications(context);
                }
                return true;
            }
        }
        return false;
    }

    public boolean archiveMed(Med med, boolean doArchive) {
        boolean updated;
        med.setArchived(doArchive);
        try {
            updated = dbHelper.updateMed(med);
        } catch (InvalidMedException | SQLException e) {
            handleMedSaveError(e);
            return false;
        }
        if (!updated) {
            handleMedSaveError(getString(R.string.error_saving_to_database));
            return false;
        }
        Med listMed = getMed(med.getId());
        listMed.setArchived(doArchive);
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.MED_ARCHIVED_OR_UNARCHIVED");
        intent.putExtra("medID", med.getId());
        sendBroadcast(intent);
        if (doArchive) {
            showToast(R.string.med_archived);
        } else {
            showToast(R.string.med_unarchived);
        }
        return false;
    }

    public void deleteMedById(int medID) {
        boolean deleted = dbHelper.deleteMedById(medID);
        if (!deleted) {
            showToast(R.string.error_deleting_med);
            return;
        }
        for (int i = 0; i < meds.size(); ++i) {
            if (meds.get(i).getId() == medID) {
                meds.remove(i);
                break;
            }
        }
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.MED_REMOVED");
        intent.putExtra("medID", medID);
        sendBroadcast(intent);
        showToast(R.string.med_deleted);
        NotificationsHelper.rescheduleAllNotifications(context);
    }

    public void sortMeds() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        medSort = prefs.getString("med_sort", getString(R.string.med_sort_value_latest));
        loadMeds();
    }

    public void repositionMed(Med med) {
        int currentPosition = -1;
        int medID = med.getId();
        Med listMed;
        int listMedID;
        int medsSize = meds.size();
        for (int i=0; i<medsSize; ++i) {
            listMed = meds.get(i);
            listMedID = listMed.getId();
            if (listMedID == medID) {
                currentPosition = i;
                break;
            }
        }
        if (currentPosition == -1) return;
        int newPosition = -1;
        meds.remove(currentPosition);
        medsSize = meds.size();
        for (int j=0; j<medsSize; ++j) {
            listMed = meds.get(j);
            if (med.sortBefore(listMed, medSort, context)) {
                newPosition = j;
                break;
            }
        }
        if (newPosition > -1) {
            meds.add(newPosition, med);
        } else {
            meds.add(med);
            newPosition = meds.size() - 1;
        }
        if (newPosition != currentPosition) {
            Intent intent = new Intent();
            intent.setAction("com.cliambrown.broadcast.MED_MOVED");
            intent.putExtra("medID", med.getId());
            sendBroadcast(intent);
        }
    }

    public void loadMoreDoses(Med med) {
        List<Dose> moreDoses = dbHelper.getDoses(med);
        med.setHasLoadedAllDoses(moreDoses.size() < 21);
        List<Integer> doseIDs = new ArrayList<>();
        for (Dose dose : moreDoses) {
            dose.updateTimes(med);
            med.addDose(dose);
            doseIDs.add(dose.getId());
            if (doseIDs.size() >= 20) break;
        }
        med.updateTimes(dbHelper);
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.DOSES_LOADED");
        intent.putExtra("medID", med.getId());
        intent.putExtra("doseIDs", (Serializable) doseIDs);
        sendBroadcast(intent);
        repositionMed(med);
    }

    public boolean addDose(Med med, Dose dose) {
        int insertID;
        try {
            insertID = dbHelper.insertDose(dose);
        } catch (InvalidDoseException | SQLException e) {
            handleDoseSaveError(e);
            return false;
        }
        if (insertID < 0) {
            handleDoseSaveError(getString(R.string.error_saving_to_database));
            return false;
        }
        dose.setId(insertID);

        med.updateTimes(dbHelper);

        dose.updateTimes(med);
        scheduleNotification(med, dose);
        med.addDose(dose);
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.DOSE_ADDED");
        intent.putExtra("medID", med.getId());
        intent.putExtra("doseID", dose.getId());
        sendBroadcast(intent);
        showToast(R.string.dose_saved);
        repositionMed(med);
        return true;
    }

    public boolean setDose(Med med, Dose dose) {

        boolean updated;
        try {
            updated = dbHelper.updateDose(dose);
        } catch (InvalidDoseException | SQLException e) {
            handleDoseSaveError(e);
            return false;
        }
        if (!updated) {
            handleDoseSaveError(getString(R.string.error_saving_to_database));
            return false;
        }

        med.updateTimes(dbHelper);
        dose.updateTimes(med);
        int fromPosition = med.setDose(dose);
        int toPosition = med.repositionDose(dose, fromPosition);
        Intent intent = new Intent();
        intent.putExtra("medID", med.getId());
        intent.putExtra("doseID", dose.getId());
        if (toPosition != fromPosition) {
            intent.setAction("com.cliambrown.broadcast.DOSE_MOVED");
            intent.putExtra("fromPosition", fromPosition);
            intent.putExtra("toPosition", toPosition);
            sendBroadcast(intent);
        } else {
            intent.setAction("com.cliambrown.broadcast.DOSE_EDITED");
        }
        sendBroadcast(intent);
        showToast(R.string.dose_saved);
        scheduleNotification(med, dose);
        repositionMed(med);
        return true;
    }

    public void removeDose(Dose dose) {
        dose.setNotify(false);
        dbHelper.deleteDoseById(dose.getId());
        for (Med med : meds) {
            if (med.getId() == dose.getMedID()) {
                scheduleNotification(med, dose);
                List<Dose> doses = med.getDoses();
                for (int i = 0; i < doses.size(); ++i) {
                    if (doses.get(i).getId() == dose.getId()) {
                        med.updateTimes(dbHelper);
                        Intent intent = new Intent();
                        intent.setAction("com.cliambrown.broadcast.DOSE_REMOVED");
                        intent.putExtra("medID", med.getId());
                        intent.putExtra("doseID", dose.getId());
                        sendBroadcast(intent);
                        repositionMed(med);
                        showToast(R.string.dose_deleted);
                        return;
                    }
                }
                return;
            }
        }
    }

    public void removeDosesByIDs(Med med, HashSet<Integer> doseIDs) {
        List<Integer> deletedDoseIDs = new ArrayList<>();
        if (!doseIDs.isEmpty()) {
            for (Dose dose: med.getDoses()) {
                int doseID = dose.getId();
                if (doseIDs.contains(doseID)) {
                    dose.setNotify(false);
                    scheduleNotification(med, dose);
                    dbHelper.deleteDoseById(doseID);
                    deletedDoseIDs.add(doseID);
                    doseIDs.remove(doseID);
                    if (doseIDs.isEmpty()) break;
                }
            }
        }
        med.updateTimes(dbHelper);
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.DOSES_REMOVED");
        intent.putExtra("medID", med.getId());
        intent.putExtra("doseIDs", (Serializable) deletedDoseIDs);
        sendBroadcast(intent);
        showToast(R.string.doses_deleted);
        repositionMed(med);
    }

    public void removeDoseAndOlder(Med med, Dose dose) {
        dbHelper.removeDoseAndOlder(med, dose);
        med.removeDoseAndOlder(dose, this);
        med.updateTimes(dbHelper);
        Intent intent = new Intent();
        intent.setAction("com.cliambrown.broadcast.DOSE_AND_OLDER_REMOVED");
        intent.putExtra("medID", med.getId());
        sendBroadcast(intent);
        repositionMed(med);
        showToast(R.string.doses_deleted);
        NotificationsHelper.rescheduleAllNotifications(context);
    }

    public void scheduleNotification(Med med, Dose dose) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        Intent intent = new Intent(context, AlarmBroadcastReceiver.class);
        intent.putExtra("doseID", dose.getId());
        intent.putExtra("medID", med.getId());
        intent.putExtra("medName", med.getName());
        intent.putExtra("setSilent", !dose.getNotifySound());
        PendingIntent pendingIntent = PendingIntent.getBroadcast(context, dose.getId(), intent, FLAG_IMMUTABLE);
        am.cancel(pendingIntent);
        if (!dose.getNotify()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                NotificationsHelper.removeNotificationId(context, dose.getId());
            }
            return;
        }
        long now = System.currentTimeMillis();
        long triggerAtMillis = (dose.getExpiresAt()) * 1000L;
        if (triggerAtMillis < now) return;

        if (hasExactAlarmPermission(am)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
        } else {
            am.setWindow(AlarmManager.RTC_WAKEUP, triggerAtMillis, 10 * 60 * 1000, pendingIntent);
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            NotificationsHelper.storeNotificationId(context, dose.getId());
        }
    }

    public boolean areNotificationsDisabled() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (!manager.areNotificationsEnabled()) return true;
            NotificationChannel channel = manager.getNotificationChannel(CHANNEL_ID);
            return channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
        } else {
            return !NotificationManagerCompat.from(context).areNotificationsEnabled();
        }
    }

    public void recordEnabledNotifications() {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean("has_enabled_notifications_once", true);
        editor.apply();
    }

    public boolean hasEnabledNotificationsOnce() {
        return prefs.getBoolean("has_enabled_notifications_once", false);
    }

    public boolean hasExactAlarmPermission() {
        return (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || hasExactAlarmPermission((AlarmManager) context.getSystemService(Context.ALARM_SERVICE))
        );
    }

    public boolean hasExactAlarmPermission(AlarmManager am) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
    }

    @SuppressLint("InlinedApi")
    public void requestExactAlarmPermission(Context activityContext) {
        if (hasExactAlarmPermission() || prefs.getBoolean("ignore_exact_alarm_permission", false)) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activityContext);
        builder.setMessage(R.string.exact_alarm_permission_explanation)
                .setTitle(R.string.permission_required)
                .setPositiveButton(R.string.continue_option, (dialog, id) -> {
                    Intent intent = new Intent();
                    intent.setAction(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                })
                .setNegativeButton(R.string.deny_permission, (dialog, id) -> {
                    dialog.dismiss();
                    SharedPreferences.Editor editor = prefs.edit();
                    editor.putBoolean("ignore_exact_alarm_permission", true);
                    editor.apply();
                });
        builder.show();
    }

    public boolean isBatteryUnrestricted() {
        PowerManager powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return powerManager.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void createNotificationChannel() {
        // Create the NotificationChannel, but only on API 26+ because
        // the NotificationChannel class is new and not in the support library
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            CharSequence name = getString(R.string.channel_name);
            String description = getString(R.string.channel_description);
            int importance = NotificationManager.IMPORTANCE_DEFAULT;
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, name, importance);
            channel.setDescription(description);
            // Register the channel with the system; you can't change the importance
            // or other notification behaviors after this
            NotificationManager notificationManager = getSystemService(NotificationManager.class);
            notificationManager.createNotificationChannel(channel);
        }
    }

    public void importFromUri(Uri uri) {
        boolean imported = false;
        try (DbHelper dbHelper = new DbHelper(context)) {
            String jsonText = Utils.readTextFromUri(uri, context);
            imported = dbHelper.importFromString(jsonText);
        } catch (IOException e) {
            handleDbError(R.string.error_importing_database, R.string.io_exception, e);
        } catch (Exception e) {
            handleDbError(getString(R.string.error_importing_database), e.getMessage(), e);
        }
        if (imported) {
            loadMeds();
            Intent broadcastIntent = new Intent();
            broadcastIntent.setAction("com.cliambrown.broadcast.DATA_IMPORTED");
            sendBroadcast(broadcastIntent);
            showToast(R.string.data_imported);
            NotificationsHelper.rescheduleAllNotifications(context);
        }
    }
}
