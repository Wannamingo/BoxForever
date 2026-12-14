import socket
import unittest

from online_m0_room import HOST, Room, contact, serve


class RoomFixtureTests(unittest.TestCase):
    def test_isolates_two_concurrent_rooms(self):
        first, second = Room(), Room()
        with serve((first, second)) as port:
            contact(port, first.tokens["offer"], b"v=0\r\ns=first\r\n")
            contact(port, second.tokens["offer"], b"v=0\r\ns=second\r\n")
            for room, marker in ((first, b"first"), (second, b"second")):
                result = contact(port, room.tokens["answer"], b"v=0\r\ns=" + marker + b" answer\r\n")
                self.assertEqual(result["peer_sdp"], b"v=0\r\ns=" + marker + b"\r\n")
                self.assertEqual({member["id"] for member in result["members"]}, {"offer", "answer"})
                self.assertEqual(contact(port, room.tokens["offer"])["peer_sdp"],
                                 b"v=0\r\ns=" + marker + b" answer\r\n")

    def test_membership_survives_control_disconnect(self):
        now = [0]
        room = Room(clock=lambda: now[0])
        with serve((room,)) as port:
            contact(port, room.tokens["offer"], b"v=0\r\ns=offer\r\n")
            contact(port, room.tokens["answer"], b"v=0\r\ns=answer\r\n")
        with self.assertRaises(ConnectionRefusedError):
            contact(port, room.tokens["offer"])

        # Verify the fault targets the control listener. UDP is a stand-in here.
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sender, \
             socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as receiver:
            receiver.bind((HOST, 0))
            receiver.settimeout(1)
            sender.sendto(b"game-path", receiver.getsockname())
            self.assertEqual(receiver.recv(64), b"game-path")

        now[0] = 5
        with serve((room,), port):
            offer = contact(port, room.tokens["offer"])
            self.assertEqual(offer["self"], "offer")
            self.assertEqual(offer["peer_sdp"], b"v=0\r\ns=answer\r\n")
            self.assertEqual({m["id"]: m["online"] for m in offer["members"]},
                             {"offer": True, "answer": False})
            for _ in range(2):
                answer = contact(port, room.tokens["answer"])
                self.assertEqual(answer["self"], "answer")
                self.assertEqual(answer["peer_sdp"], b"v=0\r\ns=offer\r\n")
                self.assertEqual(len(answer["members"]), 2)
                self.assertTrue(all(m["online"] for m in answer["members"]))

    def test_rejects_bad_token_invalid_or_replaced_sdp(self):
        room = Room()
        with serve((room,)) as port:
            with self.assertRaisesRegex(ValueError, "401"):
                contact(port, "wrong-token")
            with self.assertRaisesRegex(ValueError, "400"):
                contact(port, room.tokens["offer"], b"not SDP")
            contact(port, room.tokens["offer"], b"v=0\r\ns=original\r\n")
            with self.assertRaisesRegex(ValueError, "409"):
                contact(port, room.tokens["offer"], b"v=0\r\ns=replacement\r\n")
            self.assertEqual(contact(port, room.tokens["answer"])["peer_sdp"], b"v=0\r\ns=original\r\n")


if __name__ == "__main__":
    unittest.main()
