import 'dart:async';
import 'dart:convert';

import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../auth/api.dart';

class BankPaymentPage extends StatefulWidget {
  const BankPaymentPage({
    super.key,
    required this.session,
    required this.initial,
  });

  final Session session;
  final Map<String, dynamic> initial;

  @override
  State<BankPaymentPage> createState() => _BankPaymentPageState();
}

class _BankPaymentPageState extends State<BankPaymentPage> {
  late Map<String, dynamic> payment = widget.initial;
  final stopAt = DateTime.now().add(const Duration(minutes: 16));
  Timer? timer;
  bool busy = false;
  String? error;

  String get path => '/users/me/bank-payments/${payment['task_id']}';
  String get status => payment['status'].toString();
  bool get waiting =>
      const {'CREATING', 'PENDING', 'PROCESSING', 'UNDERPAID'}.contains(status);
  bool get completed => status == 'PAID' && payment['task_status'] != 'DRAFT';

  @override
  void initState() {
    super.initState();
    timer = Timer.periodic(const Duration(seconds: 4), (_) {
      if (!waiting || DateTime.now().isAfter(stopAt)) {
        timer?.cancel();
      } else {
        unawaited(refresh());
      }
    });
  }

  @override
  void dispose() {
    timer?.cancel();
    super.dispose();
  }

  Future<void> refresh({bool cancel = false}) async {
    if (busy || !mounted) return;
    setState(() => busy = true);
    try {
      final result = await widget.session.request(
        cancel ? '$path/cancel' : path,
        method: cancel ? 'POST' : 'GET',
      );
      if (!mounted) return;
      setState(() {
        payment = Map<String, dynamic>.from(result as Map);
        error = null;
      });
      if (!waiting) timer?.cancel();
    } catch (failure) {
      if (mounted) setState(() => error = failure.toString());
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> saveQr(String data) async {
    try {
      final path = await FilePicker.saveFile(
        dialogTitle: 'Lưu mã VietQR',
        fileName: 'TaskLy-${payment['order_code']}.png',
        type: FileType.custom,
        allowedExtensions: const ['png'],
        bytes: base64Decode(data),
      );
      if (path != null && mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(const SnackBar(content: Text('Đã lưu mã VietQR.')));
      }
    } catch (_) {
      if (mounted)
        setState(() => error = 'Chưa lưu được mã VietQR. Vui lòng thử lại.');
    }
  }

  Future<void> copy(String value) async {
    await Clipboard.setData(ClipboardData(text: value));
    if (mounted)
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('Đã sao chép.')));
  }

  Widget details(String label, Object? value, {bool money = false}) {
    if (value == null || value.toString().isEmpty)
      return const SizedBox.shrink();
    final text = value.toString();
    return ListTile(
      contentPadding: EdgeInsets.zero,
      title: Text(label),
      subtitle: SelectableText(money ? '$text đ' : text),
      trailing: IconButton(
        tooltip: 'Sao chép $label',
        icon: const Icon(Icons.copy_outlined),
        onPressed: () => unawaited(copy(text)),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final expiry = DateTime.tryParse(payment['expires_at'].toString());
    final canTransfer =
        waiting &&
        expiry != null &&
        expiry.isAfter(DateTime.now()) &&
        ((payment['remaining_amount'] as num?) ?? 0) > 0;
    final image = canTransfer ? payment['qr_image'] as String? : null;
    final subtitle = completed
        ? 'Thanh toán thành công'
        : switch (status) {
            'CANCELLED' => 'Đã hủy yêu cầu thanh toán',
            'EXPIRED' => 'Yêu cầu thanh toán đã hết hạn',
            'FAILED' => 'Yêu cầu thanh toán không thành công',
            'UNDERPAID' =>
              'Đã nhận một phần. Vui lòng chuyển số tiền còn thiếu.',
            _ => 'Đang chờ payOS xác nhận chuyển khoản',
          };
    return Scaffold(
      appBar: AppBar(title: const Text('Chuyển khoản ngân hàng (VietQR)')),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            Text(subtitle, style: Theme.of(context).textTheme.titleLarge),
            const SizedBox(height: 8),
            Text('Mã thanh toán: ${payment['order_code']}'),
            Text('Đã chuyển: ${payment['received_amount']} đ'),
            if (waiting || completed)
              Text('Còn phải chuyển: ${payment['remaining_amount']} đ'),
            if ((payment['wallet_credit'] as num? ?? 0) > 0)
              Text('Đã cộng vào số dư: ${payment['wallet_credit']} đ'),
            if (waiting && expiry != null && !expiry.isAfter(DateTime.now()))
              const Text(
                'Mã QR đã hết hạn. Vui lòng kiểm tra trạng thái giao dịch.',
              ),
            if (canTransfer && image == null)
              const Text(
                'Mã QR chưa sẵn sàng. Hãy kiểm tra lại trạng thái trước khi chuyển tiền.',
              ),
            if (waiting && image != null) ...[
              Center(
                child: Image.memory(
                  base64Decode(image),
                  width: 245,
                  height: 245,
                  gaplessPlayback: true,
                ),
              ),
              OutlinedButton.icon(
                onPressed: () => unawaited(saveQr(image)),
                icon: const Icon(Icons.download_outlined),
                label: const Text('Lưu mã QR'),
              ),
            ],
            if (canTransfer) ...[
              details('Tên người nhận', payment['account_name']),
              details('Ngân hàng', payment['bank_name'] ?? payment['bank_bin']),
              details('Số tài khoản', payment['account_number']),
              details(
                'Số tiền',
                payment['account_number'] != null
                    ? payment['remaining_amount']
                    : null,
                money: true,
              ),
              details('Nội dung chuyển khoản', payment['transfer_description']),
            ],
            if (error != null)
              Text(
                error!,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            if (busy) const LinearProgressIndicator(),
            if (waiting) ...[
              OutlinedButton(
                onPressed: busy ? null : refresh,
                child: const Text('Kiểm tra thanh toán'),
              ),
              TextButton(
                onPressed: busy ? null : () => unawaited(refresh(cancel: true)),
                child: const Text('Hủy yêu cầu thanh toán'),
              ),
            ] else
              FilledButton(
                onPressed: () => Navigator.pop(context, status),
                child: Text(completed ? 'Xem đơn hàng' : 'Quay lại'),
              ),
          ],
        ),
      ),
    );
  }
}
