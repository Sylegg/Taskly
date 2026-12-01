import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:taskly_mobile/auth/api.dart';
import 'package:taskly_mobile/features/partner/partner_benefits.dart';

void main() {
  testWidgets(
    'Wallet history explains cash, bank and zero-change settlements',
    (tester) async {
      tester.view.physicalSize = const Size(480, 1080);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);

      final session =
          Session(
              api: Api(
                base: 'http://test/api/v1',
                client: MockClient((request) async {
                  final data = switch (request.url.path) {
                    '/api/v1/partner/wallet' => {
                      'balance': 356000,
                      'config': {},
                    },
                    '/api/v1/partner/wallet/history' => {
                      'transactions': [
                        {
                          'type': 'DEPOSIT',
                          'status': 'COMPLETED',
                          'amount': 50000,
                          'created_at': '2026-12-01T09:00:00Z',
                        },
                      ],
                      'settlements': [
                        {
                          'task_id': 'a1111111-1111-4111-8111-111111111111',
                          'service_name': 'Dọn nhà theo giờ',
                          'method': 'CASH',
                          'payment_status': 'AWAITING_CASH',
                          'created_at': '2026-12-01T11:00:00Z',
                          'order_amount': 70000,
                          'balance_amount': 7000,
                          'cash_amount': 63000,
                          'platform_fee': 7000,
                          'service_income': 63000,
                          'wallet_delta': 0,
                        },
                        {
                          'task_id': 'b2222222-2222-4222-8222-222222222222',
                          'service_name': 'Giặt ủi',
                          'method': 'BANK',
                          'payment_status': 'PAID',
                    'receipt_confirmed_at': '2026-12-01T10:04:00Z',
                          'created_at': '2026-12-01T10:00:00Z',
                          'order_amount': 70000,
                          'balance_amount': 0,
                          'cash_amount': 0,
                          'platform_fee': 7000,
                          'service_income': 63000,
                          'wallet_delta': 63000,
                        },
                      ],
                    },
                    _ => [],
                  };
                  return http.Response(
                    jsonEncode({'success': true, 'data': data}),
                    200,
                    headers: {
                      'content-type': 'application/json; charset=utf-8',
                    },
                  );
                }),
              ),
            )
            ..access = 'test'
            ..expires = DateTime.now().add(const Duration(hours: 1));

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SingleChildScrollView(
              child: PartnerBenefits(session: session),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('Lịch sử'));
      await tester.pumpAndSettle();
      expect(find.text('Dọn nhà theo giờ · #A1111111'), findsOneWidget);
      expect(find.text('Khách dùng số dư  7.000đ'), findsOneWidget);
      expect(find.text('Tiền mặt cần thu  63.000đ'), findsOneWidget);
      expect(find.text('Biến động ví  0đ'), findsOneWidget);
      expect(find.text('Giặt ủi · #B2222222'), findsOneWidget);
      expect(find.text('Biến động ví  +63.000đ'), findsOneWidget);
      expect(find.textContaining('Đã xác nhận nhận tiền lúc'), findsOneWidget);
      expect(find.text('Phí nền tảng  7.000đ'), findsNWidgets(2));

      await tester.tap(find.byTooltip('Đóng'));
      await tester.pumpAndSettle();
      await tester.pumpWidget(const SizedBox());
      session.dispose();
    },
  );
}
