import unittest
from xml.etree import ElementTree

from roots.basemap import EAST, NORTH, SOUTH, WEST, VIEW_HEIGHT, VIEW_WIDTH, basemap, project


class BasemapTest(unittest.TestCase):
    def test_projection_and_viewbox_align(self):
        self.assertEqual(project(NORTH, WEST), (0, 0))
        self.assertEqual(project(SOUTH, EAST), (VIEW_WIDTH, VIEW_HEIGHT))
        x, y = project(42.337, -71.097)
        self.assertAlmostEqual(x, 892.8)
        self.assertAlmostEqual(y, 1089)
        svg = ElementTree.fromstring(basemap())
        self.assertEqual(svg.attrib["viewBox"], f"0 0 {VIEW_WIDTH} {VIEW_HEIGHT}")

    def test_basemap_is_self_contained(self):
        svg = ElementTree.fromstring(basemap())
        for element in svg.iter():
            self.assertIn(element.tag.split("}")[-1], {"svg", "g", "path", "rect", "text", "tspan"})
            for name, value in element.attrib.items():
                self.assertFalse(name.lower().startswith("on") or name.endswith("href"))
                self.assertNotIn("url(", value)
