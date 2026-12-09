import io

# ---------------- layout：两张卡片合并为一张 ----------------
lp = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\res\layout\activity_main.xml'
lines = io.open(lp, encoding='utf-8').read().split('\n')

start = None
end = None
for i, line in enumerate(lines):
    if line.strip() == '<!-- 启动 -->':
        start = i
    if start is not None and i > start and line.strip() == '<!-- 停止 -->':
        # 停止卡片从下一行开始，找到它的闭合 </LinearLayout>
        j = i
        while j < len(lines):
            if lines[j].strip() == '</LinearLayout>':
                end = j
                break
            j += 1
        break

assert start is not None and end is not None, 'card block not found'

block = '''        <!-- 启动 / 停止：同一按钮按运行状态切换 -->
        <LinearLayout
            android:id="@+id/toggleCard"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="16dp"
            android:background="@drawable/bg_button_start"
            android:clickable="true"
            android:focusable="true"
            android:gravity="center_vertical"
            android:orientation="horizontal"
            android:paddingStart="20dp"
            android:paddingTop="18dp"
            android:paddingEnd="20dp"
            android:paddingBottom="18dp">

            <ImageView
                android:id="@+id/toggleIcon"
                android:layout_width="44dp"
                android:layout_height="44dp"
                android:background="@drawable/bg_power_icon"
                android:contentDescription="启动实时推理"
                android:padding="11dp"
                android:src="@drawable/ic_power_dark" />

            <LinearLayout
                android:layout_width="0dp"
                android:layout_height="wrap_content"
                android:layout_marginStart="14dp"
                android:layout_weight="1"
                android:orientation="vertical">

                <TextView
                    android:id="@+id/toggleTitle"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="启动"
                    android:textColor="@color/start_text"
                    android:textSize="21sp"
                    android:textStyle="bold" />

                <TextView
                    android:id="@+id/toggleSubtitle"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="2dp"
                    android:text="启动实时推理"
                    android:textColor="@color/start_text_sub"
                    android:textSize="12sp" />
            </LinearLayout>
        </LinearLayout>'''

lines[start:end + 1] = block.split('\n')
io.open(lp, 'w', encoding='utf-8', newline='\n').write('\n'.join(lines))
print('layout merged; startCard left:', 'startCard' in '\n'.join(lines), '| toggleCard:', 'toggleCard' in '\n'.join(lines))

# ---------------- MainActivity ----------------
mp = r'C:\Users\99541\WorkBuddy\2026-11-27-22-01-53\YuRemote\app\src\main\java\com\yu\remote\MainActivity.java'
s = io.open(mp, encoding='utf-8').read()

s = s.replace('''    private View startCard;
    private View stopCard;''', '''    private View toggleCard;
    private TextView toggleTitle;
    private TextView toggleSubtitle;
    private ImageView toggleIcon;
    /** 当前是否处于运行（或正在启动）状态，决定按钮显示启动还是停止。 */
    private boolean runtimeActive;''', 1)

s = s.replace('''        startCard = findViewById(R.id.startCard);
        stopCard = findViewById(R.id.stopCard);''', '''        toggleCard = findViewById(R.id.toggleCard);
        toggleTitle = (TextView) findViewById(R.id.toggleTitle);
        toggleSubtitle = (TextView) findViewById(R.id.toggleSubtitle);
        toggleIcon = (ImageView) findViewById(R.id.toggleIcon);''', 1)

s = s.replace('''        startCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                if (commitAddress()) {
                    perform(true);
                }
            }
        });

        stopCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                if (commitAddress()) {
                    perform(false);
                }
            }
        });''', '''        toggleCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
                if (commitAddress()) {
                    perform(!runtimeActive);
                }
            }
        });''', 1)

s = s.replace('''    private void setCardsEnabled(boolean enabled) {
        startCard.setEnabled(enabled);
        stopCard.setEnabled(enabled);
        startCard.setAlpha(enabled ? 1f : 0.55f);
        stopCard.setAlpha(enabled ? 1f : 0.55f);
    }''', '''    private void setCardsEnabled(boolean enabled) {
        toggleCard.setEnabled(enabled);
        toggleCard.setAlpha(enabled ? 1f : 0.55f);
    }

    /** 单个启停按钮的文案与配色：未运行=启动（绿），运行中=停止（红）。 */
    private void renderToggle(String state, boolean running) {
        boolean active = running || "starting".equals(state);
        runtimeActive = active;
        toggleCard.setBackgroundResource(active
                ? R.drawable.bg_button_stop : R.drawable.bg_button_start);
        toggleIcon.setBackgroundResource(active
                ? R.drawable.bg_power_icon_stop : R.drawable.bg_power_icon);
        toggleIcon.setImageResource(active ? R.drawable.ic_power_light : R.drawable.ic_power_dark);
        toggleTitle.setText(active ? "停止" : "启动");
        toggleSubtitle.setText(active ? "停止实时推理" : "启动实时推理");
        toggleTitle.setTextColor(getResources().getColor(
                active ? R.color.stop_text : R.color.start_text));
        toggleSubtitle.setTextColor(getResources().getColor(
                active ? R.color.stop_text_sub : R.color.start_text_sub));
        String label = active ? "停止实时推理" : "启动实时推理";
        toggleCard.setContentDescription(label);
        toggleIcon.setContentDescription(label);
    }''', 1)

# applyRuntime 末尾接入按钮渲染
s = s.replace('''        String lastError = runtime.optString("last_error", "");
        errorValue.setText(TextUtils.isEmpty(lastError) ? "无" : lastError);
    }''', '''        String lastError = runtime.optString("last_error", "");
        errorValue.setText(TextUtils.isEmpty(lastError) ? "无" : lastError);

        renderToggle(state, running);
    }''', 1)

io.open(mp, 'w', encoding='utf-8', newline='\n').write(s)
print('activity: startCard left', 'startCard' in s, '| toggleCard', s.count('toggleCard'), '| renderToggle', s.count('renderToggle'))
