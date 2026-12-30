package com.pocketbridge;

import android.content.Context;
import android.database.Cursor;
import android.os.Build;
import android.provider.CallLog;
import android.provider.Telephony;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SMS and call-log reads (and SMS sends) for the laptop browser's Messages
 * and Calls cards. Everything is behind the messages/calls feature switches
 * (off by default) and the matching Android runtime permissions; a missing
 * permission surfaces as a SecurityException, which the server turns into a
 * plain "permission needed" 403 instead of a crash. Other provider hiccups
 * degrade to an empty list rather than an error page.
 */
final class PhoneTelephony {

    private PhoneTelephony() { }

    /** Latest message per conversation thread, newest thread first, with a message count. */
    static JSONArray threads(Context context) {
        Map<Long, JSONObject> byThread = new LinkedHashMap<>();
        Cursor cursor = null;
        try {
            String[] projection = {
                    Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                    Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ };
            cursor = context.getContentResolver().query(
                    Telephony.Sms.CONTENT_URI, projection, null, null, Telephony.Sms.DATE + " DESC");
            if (cursor == null) return new JSONArray();
            int iThread = cursor.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID);
            int iAddress = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS);
            int iBody = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY);
            int iDate = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE);
            int iType = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE);
            int iRead = cursor.getColumnIndexOrThrow(Telephony.Sms.READ);
            int rows = 0;
            while (cursor.moveToNext() && rows < 500) {
                rows++;
                long threadId = cursor.getLong(iThread);
                JSONObject thread = byThread.get(threadId);
                if (thread == null) {
                    thread = new JSONObject();
                    try {
                        thread.put("threadId", threadId)
                                .put("address", cursor.getString(iAddress) == null ? "" : cursor.getString(iAddress))
                                .put("body", cursor.getString(iBody) == null ? "" : cursor.getString(iBody))
                                .put("date", cursor.getLong(iDate))
                                .put("type", cursor.getInt(iType))
                                .put("read", cursor.getInt(iRead) != 0)
                                .put("count", 1);
                    } catch (Exception ignored) { }
                    byThread.put(threadId, thread);
                } else {
                    try {
                        thread.put("count", thread.optInt("count", 1) + 1);
                        if (cursor.getInt(iRead) == 0) thread.put("read", false);
                    } catch (Exception ignored) { }
                }
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (Exception ignored) {
            // Fall through with whatever was gathered.
        } finally {
            if (cursor != null) cursor.close();
        }
        JSONArray result = new JSONArray();
        for (JSONObject thread : byThread.values()) result.put(thread);
        return result;
    }

    /** One conversation, oldest first, capped for the browser page. */
    static JSONArray threadMessages(Context context, long threadId, int limit) {
        JSONArray result = new JSONArray();
        Cursor cursor = null;
        try {
            String[] projection = {
                    Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                    Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ };
            cursor = context.getContentResolver().query(
                    Telephony.Sms.CONTENT_URI, projection,
                    Telephony.Sms.THREAD_ID + "=?", new String[]{String.valueOf(threadId)},
                    Telephony.Sms.DATE + " ASC");
            if (cursor == null) return result;
            int iId = cursor.getColumnIndexOrThrow(Telephony.Sms._ID);
            int iAddress = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS);
            int iBody = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY);
            int iDate = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE);
            int iType = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE);
            int iRead = cursor.getColumnIndexOrThrow(Telephony.Sms.READ);
            int cap = Math.max(1, Math.min(limit, 200));
            while (cursor.moveToNext() && result.length() < cap) {
                JSONObject item = new JSONObject();
                try {
                    item.put("id", cursor.getLong(iId))
                            .put("address", cursor.getString(iAddress) == null ? "" : cursor.getString(iAddress))
                            .put("body", cursor.getString(iBody) == null ? "" : cursor.getString(iBody))
                            .put("date", cursor.getLong(iDate))
                            .put("type", cursor.getInt(iType))
                            .put("read", cursor.getInt(iRead) != 0);
                } catch (Exception ignored) {
                    continue;
                }
                result.put(item);
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (Exception ignored) {
            // Return what we have.
        } finally {
            if (cursor != null) cursor.close();
        }
        return result;
    }

    /** Sends an SMS (long texts are split into parts by the framework). */
    static void sendSms(Context context, String address, String text) {
        android.telephony.SmsManager sms;
        if (Build.VERSION.SDK_INT >= 31) {
            sms = context.getSystemService(android.telephony.SmsManager.class);
        } else {
            sms = android.telephony.SmsManager.getDefault();
        }
        if (sms == null) throw new IllegalStateException("SMS is not available on this phone.");
        ArrayList<String> parts = sms.divideMessage(text);
        if (parts == null || parts.size() <= 1) {
            sms.sendTextMessage(address, null, text, null, null);
        } else {
            sms.sendMultipartTextMessage(address, null, parts, null, null);
        }
    }

    /** Recent calls, newest first: number, name, type (1 in, 2 out, 3 missed), date, duration. */
    static JSONArray calls(Context context, int limit) {
        JSONArray result = new JSONArray();
        Cursor cursor = null;
        try {
            String[] projection = {
                    CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
                    CallLog.Calls.DATE, CallLog.Calls.DURATION };
            cursor = context.getContentResolver().query(
                    CallLog.Calls.CONTENT_URI, projection, null, null, CallLog.Calls.DATE + " DESC");
            if (cursor == null) return result;
            int iNumber = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER);
            int iName = cursor.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME);
            int iType = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE);
            int iDate = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE);
            int iDuration = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION);
            int cap = Math.max(1, Math.min(limit, 100));
            while (cursor.moveToNext() && result.length() < cap) {
                JSONObject item = new JSONObject();
                try {
                    item.put("number", cursor.getString(iNumber) == null ? "" : cursor.getString(iNumber))
                            .put("name", cursor.getString(iName) == null ? "" : cursor.getString(iName))
                            .put("type", cursor.getInt(iType))
                            .put("date", cursor.getLong(iDate))
                            .put("duration", cursor.getLong(iDuration));
                } catch (Exception ignored) {
                    continue;
                }
                result.put(item);
            }
        } catch (SecurityException denied) {
            throw denied;
        } catch (Exception ignored) {
            // Return what we have.
        } finally {
            if (cursor != null) cursor.close();
        }
        return result;
    }
}
