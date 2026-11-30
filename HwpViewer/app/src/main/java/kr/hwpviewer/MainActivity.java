package kr.hwpviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_OPEN = 1;
    private final List<Recents.Item> items = new ArrayList<>();
    private RecentAdapter adapter;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        findViewById(R.id.btnOpen).setOnClickListener(v -> openPicker());
        empty = findViewById(R.id.empty);
        ListView list = findViewById(R.id.list);
        adapter = new RecentAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> openViewer(items.get(pos).uri, items.get(pos).name));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Recents.Item it = items.get(pos);
            new AlertDialog.Builder(this)
                    .setTitle(it.name)
                    .setItems(new String[]{"열기", "목록에서 삭제"}, (d, which) -> {
                        if (which == 0) openViewer(it.uri, it.name);
                        else { Recents.remove(this, it.uri); refresh(); }
                    }).show();
            return true;
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        items.clear();
        items.addAll(Recents.load(this));
        adapter.notifyDataSetChanged();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void openPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*"); // 기기마다 HWP MIME 타입이 달라 전체 파일에서 고르게 함
        try {
            startActivityForResult(i, REQ_OPEN);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "파일 선택기를 열 수 없습니다.", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_OPEN || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        String name = Recents.displayName(this, uri);
        Recents.add(this, uri, name);
        openViewer(uri, name);
    }

    private void openViewer(Uri uri, String name) {
        Intent v = new Intent(this, ViewerActivity.class);
        v.setAction(Intent.ACTION_VIEW);
        v.setData(uri);
        v.putExtra(ViewerActivity.EXTRA_NAME, name);
        v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(v);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "최근 목록 지우기");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            Recents.clear(this);
            refresh();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private class RecentAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int pos, View v, ViewGroup parent) {
            if (v == null) v = getLayoutInflater().inflate(R.layout.item_recent, parent, false);
            Recents.Item it = items.get(pos);
            String n = it.name.toLowerCase();
            ((TextView) v.findViewById(R.id.badge)).setText(n.endsWith(".hwpx") ? "HWPX" : "HWP");
            ((TextView) v.findViewById(R.id.name)).setText(it.name);
            return v;
        }
    }
}
